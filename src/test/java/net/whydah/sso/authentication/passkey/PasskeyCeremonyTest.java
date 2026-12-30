package net.whydah.sso.authentication.passkey;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.upokecenter.cbor.CBORObject;
import com.yubico.webauthn.AssertionRequest;
import com.yubico.webauthn.AssertionResult;
import com.yubico.webauthn.FinishAssertionOptions;
import com.yubico.webauthn.FinishRegistrationOptions;
import com.yubico.webauthn.RegistrationResult;
import com.yubico.webauthn.StartAssertionOptions;
import com.yubico.webauthn.StartRegistrationOptions;
import com.yubico.webauthn.data.AuthenticatorSelectionCriteria;
import com.yubico.webauthn.data.ByteArray;
import com.yubico.webauthn.data.PublicKeyCredential;
import com.yubico.webauthn.data.PublicKeyCredentialCreationOptions;
import com.yubico.webauthn.data.ResidentKeyRequirement;
import com.yubico.webauthn.data.UserIdentity;
import com.yubico.webauthn.data.UserVerificationRequirement;
import com.yubico.webauthn.exception.AssertionFailedException;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.Properties;
import java.util.UUID;

import static org.junit.Assert.*;

/**
 * Full WebAuthn add + sign-in + remove through the real Yubico RelyingParty and the real store (an in-memory
 * H2 database, the same SQL as the embedded file), with a software authenticator standing in for the phone.
 */
public class PasskeyCeremonyTest {
	private static final ObjectMapper JSON = new ObjectMapper();
	private static final String ORIGIN = "https://whydahdev.cantara.no";

	private Passkeys pk;
	private String uid;

	@Before
	public void setUp() {
		Properties p = new Properties();
		p.setProperty("passkey.db.url", "jdbc:h2:mem:ceremony-" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
		PasskeyConfig c = new PasskeyConfig(p, "https://whydahdev.cantara.no/sso/");
		pk = new Passkeys(c, new PasskeyStore(c), id -> "[]", () -> null);
		uid = "test-" + UUID.randomUUID();
	}

	@Test
	public void addPasskeyThenSignInThenRemove() throws Exception {
		SoftAuthenticator phone = new SoftAuthenticator();

		// add, as PasskeyController.registerStart/Finish do
		PublicKeyCredentialCreationOptions options = pk.rp.startRegistration(StartRegistrationOptions.builder()
				.user(UserIdentity.builder().name("anna").displayName("Anna Test").id(pk.store.userHandle(uid, "anna")).build())
				.authenticatorSelection(AuthenticatorSelectionCriteria.builder()
						.residentKey(ResidentKeyRequirement.REQUIRED).userVerification(UserVerificationRequirement.REQUIRED).build())
				.build());
		options = options.toBuilder().excludeCredentials(pk.store.getCredentialIdsForUsername(uid)).build();
		options = PublicKeyCredentialCreationOptions.fromJson(options.toJson()); // round trip as through Hazelcast
		String regJson = phone.create(JSON.readTree(options.toCredentialsCreateJson()));
		RegistrationResult reg = pk.rp.finishRegistration(FinishRegistrationOptions.builder()
				.request(options).response(PublicKeyCredential.parseRegistrationResponseJson(regJson)).build());
		pk.store.add(uid, options.getUser().getId(), reg.getKeyId().getId(), reg.getPublicKeyCose(), reg.getSignatureCount(), "iPhone");
		assertEquals(1, pk.store.count(uid));
		assertEquals("anna", pk.store.usernameFor(uid).orElse(null));

		// the second add on the same phone is told to skip this credential
		PublicKeyCredentialCreationOptions again = pk.rp.startRegistration(StartRegistrationOptions.builder()
				.user(UserIdentity.builder().name("anna").displayName("Test").id(pk.store.userHandle(uid, "anna")).build()).build());
		again = again.toBuilder().excludeCredentials(pk.store.getCredentialIdsForUsername(uid)).build();
		assertEquals(1, again.getExcludeCredentials().get().size());
		assertEquals(options.getUser().getId(), again.getUser().getId());

		// sign in, as PasskeyController.loginStart/Finish do (discoverable: no username given)
		AssertionRequest ar = AssertionRequest.fromJson(pk.rp.startAssertion(StartAssertionOptions.builder()
				.userVerification(UserVerificationRequirement.REQUIRED).build()).toJson());
		String assertionJson = phone.get(JSON.readTree(ar.toCredentialsGetJson()));
		AssertionResult r = pk.rp.finishAssertion(FinishAssertionOptions.builder()
				.request(ar).response(PublicKeyCredential.parseAssertionResponseJson(assertionJson)).build());
		assertTrue(r.isSuccess());
		assertEquals("the store maps the passkey back to the uid", uid, r.getUsername());
		pk.store.markUsed(r.getCredential().getCredentialId(), r.getSignatureCount());
		assertNotNull(pk.store.list(uid).get(0).lastUsed());

		// a replayed answer to a new challenge is refused
		AssertionRequest ar2 = pk.rp.startAssertion(StartAssertionOptions.builder().userVerification(UserVerificationRequirement.REQUIRED).build());
		try {
			pk.rp.finishAssertion(FinishAssertionOptions.builder()
					.request(ar2).response(PublicKeyCredential.parseAssertionResponseJson(assertionJson)).build());
			fail("replay must be refused");
		} catch (AssertionFailedException expected) {
		}

		// another user cannot remove it; the owner can, and then it no longer signs in
		assertFalse(pk.store.remove("someone-else", pk.store.list(uid).get(0).id()));
		assertTrue(pk.store.remove(uid, pk.store.list(uid).get(0).id()));
		assertEquals(0, pk.store.count(uid));
		AssertionRequest ar3 = pk.rp.startAssertion(StartAssertionOptions.builder().userVerification(UserVerificationRequirement.REQUIRED).build());
		String afterRemove = phone.get(JSON.readTree(ar3.toCredentialsGetJson()));
		try {
			AssertionResult gone = pk.rp.finishAssertion(FinishAssertionOptions.builder()
					.request(ar3).response(PublicKeyCredential.parseAssertionResponseJson(afterRemove)).build());
			assertFalse(gone.isSuccess());
		} catch (AssertionFailedException expected) {
		}
	}

	@Test
	public void theEmbeddedFileKeepsPasskeysAcrossARestart() throws Exception {
		java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("pk-file");
		Properties p = new Properties();
		p.setProperty("passkey.db.url", "jdbc:h2:file:" + dir.resolve("passkeys") + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE");
		PasskeyConfig c = new PasskeyConfig(p, "https://whydahdev.cantara.no/sso/");
		PasskeyStore first = new PasskeyStore(c);
		com.yubico.webauthn.data.ByteArray handle = first.userHandle(uid, "anna");
		first.add(uid, handle, new com.yubico.webauthn.data.ByteArray(new byte[]{1, 2, 3}), new com.yubico.webauthn.data.ByteArray(new byte[]{4}), 0, "Mac");
		// a second store on the same file, as after a restart
		PasskeyStore again = new PasskeyStore(c);
		assertEquals(1, again.count(uid));
		assertEquals(handle, again.userHandle(uid, "anna-renamed"));
		assertEquals("anna-renamed", again.usernameFor(uid).orElse(null));
		assertTrue(java.nio.file.Files.exists(dir.resolve("passkeys.mv.db")));
	}

	/** A minimal platform authenticator: one ES256 discoverable credential, "none" attestation, UV always done. */
	static final class SoftAuthenticator {
		private final KeyPair keys;
		private final byte[] credentialId = new byte[16];
		private byte[] userHandle;
		private int counter;

		SoftAuthenticator() throws Exception {
			KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
			g.initialize(new ECGenParameterSpec("secp256r1"));
			keys = g.generateKeyPair();
			new SecureRandom().nextBytes(credentialId);
		}

		String create(JsonNode wrapped) throws Exception {
			JsonNode o = wrapped.path("publicKey");
			String rpId = o.path("rp").path("id").asText();
			userHandle = b64d(o.path("user").path("id").asText());
			byte[] clientData = clientData("webauthn.create", o.path("challenge").asText());

			ECPublicKey pub = (ECPublicKey) keys.getPublic();
			CBORObject cose = CBORObject.NewMap()
					.Add(1, 2).Add(3, -7).Add(-1, 1)
					.Add(-2, unsigned32(pub.getW().getAffineX()))
					.Add(-3, unsigned32(pub.getW().getAffineY()));
			ByteArrayOutputStream auth = new ByteArrayOutputStream();
			auth.write(sha256(rpId.getBytes(StandardCharsets.UTF_8)));
			auth.write(0x45); // UP | UV | AT
			auth.write(ByteBuffer.allocate(4).putInt(counter).array());
			auth.write(new byte[16]); // aaguid
			auth.write(ByteBuffer.allocate(2).putShort((short) credentialId.length).array());
			auth.write(credentialId);
			auth.write(cose.EncodeToBytes());
			byte[] attestation = CBORObject.NewMap().Add("fmt", "none").Add("attStmt", CBORObject.NewMap()).Add("authData", auth.toByteArray()).EncodeToBytes();

			return JSON.createObjectNode()
					.put("type", "public-key").put("id", b64(credentialId)).put("rawId", b64(credentialId))
					.<com.fasterxml.jackson.databind.node.ObjectNode>set("response", JSON.createObjectNode()
							.put("clientDataJSON", b64(clientData)).put("attestationObject", b64(attestation)))
					.set("clientExtensionResults", JSON.createObjectNode()).toString();
		}

		String get(JsonNode wrapped) throws Exception {
			JsonNode o = wrapped.path("publicKey");
			byte[] clientData = clientData("webauthn.get", o.path("challenge").asText());
			counter++;
			ByteArrayOutputStream auth = new ByteArrayOutputStream();
			auth.write(sha256(o.path("rpId").asText().getBytes(StandardCharsets.UTF_8)));
			auth.write(0x05); // UP | UV
			auth.write(ByteBuffer.allocate(4).putInt(counter).array());
			byte[] authData = auth.toByteArray();
			Signature s = Signature.getInstance("SHA256withECDSA");
			s.initSign(keys.getPrivate());
			s.update(authData);
			s.update(sha256(clientData));
			return JSON.createObjectNode()
					.put("type", "public-key").put("id", b64(credentialId)).put("rawId", b64(credentialId))
					.<com.fasterxml.jackson.databind.node.ObjectNode>set("response", JSON.createObjectNode()
							.put("clientDataJSON", b64(clientData)).put("authenticatorData", b64(authData))
							.put("signature", b64(s.sign())).put("userHandle", b64(userHandle)))
					.set("clientExtensionResults", JSON.createObjectNode()).toString();
		}

		private static byte[] clientData(String type, String challenge) {
			return ("{\"type\":\"" + type + "\",\"challenge\":\"" + challenge + "\",\"origin\":\"" + ORIGIN + "\",\"crossOrigin\":false}")
					.getBytes(StandardCharsets.UTF_8);
		}

		private static byte[] unsigned32(BigInteger v) {
			byte[] b = v.toByteArray();
			byte[] out = new byte[32];
			int n = Math.min(b.length, 32);
			System.arraycopy(b, b.length - n, out, 32 - n, n);
			return out;
		}

		private static byte[] sha256(byte[] b) throws Exception {
			return MessageDigest.getInstance("SHA-256").digest(b);
		}

		private static String b64(byte[] b) {
			return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
		}

		private static byte[] b64d(String s) {
			return Base64.getUrlDecoder().decode(s);
		}
	}
}
