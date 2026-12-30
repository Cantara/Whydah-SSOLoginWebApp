package net.whydah.sso.authentication.passkey;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yubico.webauthn.AssertionRequest;
import com.yubico.webauthn.AssertionResult;
import com.yubico.webauthn.FinishAssertionOptions;
import com.yubico.webauthn.FinishRegistrationOptions;
import com.yubico.webauthn.RegistrationResult;
import com.yubico.webauthn.StartAssertionOptions;
import com.yubico.webauthn.StartRegistrationOptions;
import com.yubico.webauthn.data.AuthenticatorSelectionCriteria;
import com.yubico.webauthn.data.PublicKeyCredential;
import com.yubico.webauthn.data.PublicKeyCredentialCreationOptions;
import com.yubico.webauthn.data.ResidentKeyRequirement;
import com.yubico.webauthn.data.UserIdentity;
import com.yubico.webauthn.data.UserVerificationRequirement;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import net.whydah.sso.authentication.CookieManager;
import net.whydah.sso.authentication.whydah.clients.WhydahServiceClient;
import net.whydah.sso.dao.SessionDao;
import net.whydah.sso.user.helpers.UserTokenXpathHelper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.ExtendedModelMap;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;

import java.util.UUID;

/**
 * Passkey endpoints, ported from the 1881 SSO. All but /passkey/token are POST with the page's CSRFtoken
 * and answer JSON. With passkey.enabled=false every one of them answers 404.
 *
 *  passkey/register/start|finish : add a passkey for the signed-in user
 *  passkey/login/start|finish    : sign in with a passkey. On success the SSO cookie is set and the page
 *                                  reloads /login with its own redirectURI, so the normal hand-over runs unchanged.
 *  passkey/list, passkey/remove  : the signed-in user's own passkeys
 *  passkey/token (GET)           : a fresh CSRF token (bound to this browser) for a page left open past the token's lifetime
 *                                  (same-origin only: another site cannot read the answer)
 *
 * Passkeys are discoverable and require user verification (face, fingerprint or device PIN), so a passkey
 * is a full sign-in on its own. Admin accounts (passkey.password_only.roles) can never add or use one:
 * checked against UAS by uid, failing closed.
 */
@Controller
public class PasskeyController {
	private static final Logger log = LoggerFactory.getLogger(PasskeyController.class);
	private static final ObjectMapper JSON = new ObjectMapper();
	private static final String JSON_TYPE = "application/json;charset=UTF-8";

	@RequestMapping(value = "/passkey/token", method = RequestMethod.GET)
	public ResponseEntity<String> token(HttpServletResponse response) {
		if (!Passkeys.enabled()) {
			return ResponseEntity.notFound().build();
		}
		CookieManager.addSecurityHTTPHeaders(response);
		return ResponseEntity.ok().header("Content-Type", JSON_TYPE).header("Cache-Control", "no-store")
				.body(JSON.createObjectNode().put("csrf", SessionDao.instance.getCSRFtoken()).toString());
	}

	// ---------- add a passkey ----------

	@RequestMapping(value = "/passkey/register/start", method = RequestMethod.POST)
	public ResponseEntity<String> registerStart(HttpServletRequest request, HttpServletResponse response) {
		Guard g = guard(request, response, true);
		if (g.error != null) return g.error;
		Passkeys pk = Passkeys.get();
		String uid = UserTokenXpathHelper.getUserID(g.userTokenXml);
		String username = UserTokenXpathHelper.getUserName(g.userTokenXml);
		if (!pk.mayUse(uid, username)) {
			return error(403, "Passkeys are not available for this account.");
		}
		try {
			PublicKeyCredentialCreationOptions options = pk.rp.startRegistration(StartRegistrationOptions.builder()
					.user(UserIdentity.builder()
							.name(username)
							.displayName(displayName(g.userTokenXml, username))
							.id(pk.store.userHandle(uid, username))
							.build())
					.authenticatorSelection(AuthenticatorSelectionCriteria.builder()
							.residentKey(ResidentKeyRequirement.REQUIRED)
							.userVerification(UserVerificationRequirement.REQUIRED)
							.build())
					.timeout(120_000L)
					.build());
			// The library looks up existing credentials by user.name; ours are keyed by uid, so set them here.
			options = options.toBuilder().excludeCredentials(pk.store.getCredentialIdsForUsername(uid)).build();
			String ceremony = UUID.randomUUID().toString();
			ObjectNode state = JSON.createObjectNode().put("type", "register").put("uid", uid).put("request", options.toJson());
			pk.putCeremony(ceremony, state.toString());
			ObjectNode out = JSON.createObjectNode().put("ceremony", ceremony);
			out.set("options", JSON.readTree(options.toCredentialsCreateJson()));
			return ok(out.toString());
		} catch (Exception e) {
			log.error("passkey register/start failed for uid {}", uid, e);
			return error(500, "Could not start. Please try again.");
		}
	}

	@RequestMapping(value = "/passkey/register/finish", method = RequestMethod.POST)
	public ResponseEntity<String> registerFinish(HttpServletRequest request, HttpServletResponse response) {
		Guard g = guard(request, response, true);
		if (g.error != null) return g.error;
		Passkeys pk = Passkeys.get();
		String uid = UserTokenXpathHelper.getUserID(g.userTokenXml);
		try {
			ObjectNode state = ceremony(pk, request.getParameter("ceremony"), "register");
			if (state == null || uid == null || !uid.equals(state.path("uid").asText())) {
				return error(400, "That took too long. Please try again.");
			}
			PublicKeyCredentialCreationOptions options = PublicKeyCredentialCreationOptions.fromJson(state.path("request").asText());
			RegistrationResult r = pk.rp.finishRegistration(FinishRegistrationOptions.builder()
					.request(options)
					.response(PublicKeyCredential.parseRegistrationResponseJson(request.getParameter("credential")))
					.build());
			String device = Passkeys.deviceName(request.getHeader("User-Agent"));
			pk.store.add(uid, options.getUser().getId(), r.getKeyId().getId(), r.getPublicKeyCose(), r.getSignatureCount(), device);
			log.info("Passkey added for uid {} ({})", uid, device);
			return ok(JSON.createObjectNode().put("ok", true).put("device", device).toString());
		} catch (Exception e) {
			log.warn("passkey register/finish refused for uid {}: {}", uid, e.toString());
			return error(400, "The passkey could not be added. Please try again.");
		}
	}

	// ---------- sign in with a passkey ----------

	@RequestMapping(value = "/passkey/login/start", method = RequestMethod.POST)
	public ResponseEntity<String> loginStart(HttpServletRequest request, HttpServletResponse response) {
		Guard g = guard(request, response, false);
		if (g.error != null) return g.error;
		Passkeys pk = Passkeys.get();
		if (!pk.ceremonyStarts.tryAcquire(clientIp(request))) {
			return error(429, "Too many attempts. Wait a moment and try again.");
		}
		try {
			AssertionRequest ar = pk.rp.startAssertion(StartAssertionOptions.builder()
					.userVerification(UserVerificationRequirement.REQUIRED)
					.timeout(300_000L)
					.build());
			String ceremony = UUID.randomUUID().toString();
			pk.putCeremony(ceremony, JSON.createObjectNode().put("type", "login").put("request", ar.toJson()).toString());
			ObjectNode out = JSON.createObjectNode().put("ceremony", ceremony);
			out.set("options", JSON.readTree(ar.toCredentialsGetJson()));
			return ok(out.toString());
		} catch (Exception e) {
			log.error("passkey login/start failed", e);
			return error(500, "Passkey sign-in is not available right now. Please use your password.");
		}
	}

	@RequestMapping(value = "/passkey/login/finish", method = RequestMethod.POST)
	public ResponseEntity<String> loginFinish(HttpServletRequest request, HttpServletResponse response) {
		Guard g = guard(request, response, false);
		if (g.error != null) return g.error;
		Passkeys pk = Passkeys.get();
		String ip = clientIp(request);
		if (pk.loginFailures.isBlocked(ip)) {
			return error(429, "Too many failed attempts. Wait a few minutes and try again.");
		}
		String uid = null;
		try {
			ObjectNode state = ceremony(pk, request.getParameter("ceremony"), "login");
			if (state == null) {
				return error(400, "That took too long. Please try again.");
			}
			AssertionResult r = pk.rp.finishAssertion(FinishAssertionOptions.builder()
					.request(AssertionRequest.fromJson(state.path("request").asText()))
					.response(PublicKeyCredential.parseAssertionResponseJson(request.getParameter("credential")))
					.build());
			if (!r.isSuccess()) {
				pk.loginFailures.tryAcquire(ip);
				return error(401, "That passkey was not accepted. Please use your password.");
			}
			uid = r.getUsername(); // our store's "username" is the Whydah uid
			if (pk.removeIfUserDeleted(uid)) {
				return error(401, "That passkey was not accepted. Please use your password.");
			}
			String username = pk.store.usernameFor(uid).orElse(null);
			if (!pk.config.allows(username) || pk.isPasswordOnly(uid)) {
				log.warn("Passkey sign-in refused for uid {} ip={}: not allowed for this account", uid, ip);
				return error(403, "Passkeys are not available for this account. Please use your password.");
			}

			WhydahServiceClient client = SessionDao.instance.getServiceClient();
			String userTokenXml = client.logOnBySharedSecrect(username, UUID.randomUUID().toString());
			if (userTokenXml == null || !uid.equals(UserTokenXpathHelper.getUserID(userTokenXml))) {
				log.error("Passkey sign-in: STS logon for uid {} returned {}", uid,
						userTokenXml == null ? "nothing" : "another account (uid " + UserTokenXpathHelper.getUserID(userTokenXml) + ")");
				release(client, userTokenXml);
				return error(500, "We could not sign you in with your passkey. Please use your password.");
			}
			pk.store.markUsed(r.getCredential().getCredentialId(), r.getSignatureCount());
			Integer lifetime = WhydahServiceClient.calculateTokenRemainingLifetimeInSeconds(userTokenXml);
			CookieManager.createAndSetUserTokenCookie(UserTokenXpathHelper.getUserTokenId(userTokenXml), lifetime, request, response);
			pk.loginFailures.reset(ip);
			log.info("Passkey sign-in OK for uid {} ip={}", uid, ip);
			return ok("{\"ok\":true}");
		} catch (Exception e) {
			pk.loginFailures.tryAcquire(ip);
			log.warn("Passkey sign-in refused ip={} uid={}: {}", ip, uid, e.toString());
			return error(401, "That passkey was not accepted. Please use your password.");
		}
	}

	// ---------- the user's own passkeys ----------

	@RequestMapping(value = "/passkey/list", method = RequestMethod.POST)
	public ResponseEntity<String> list(HttpServletRequest request, HttpServletResponse response) {
		Guard g = guard(request, response, true);
		if (g.error != null) return g.error;
		Passkeys pk = Passkeys.get();
		String uid = UserTokenXpathHelper.getUserID(g.userTokenXml);
		String username = UserTokenXpathHelper.getUserName(g.userTokenXml);
		try {
			ArrayNode arr = JSON.createArrayNode();
			for (PasskeyStore.Passkey p : pk.store.list(uid)) {
				ObjectNode o = arr.addObject().put("id", p.id()).put("device", p.deviceName()).put("created", p.created().toInstant().toString());
				if (p.lastUsed() != null) o.put("lastUsed", p.lastUsed().toInstant().toString());
			}
			ObjectNode out = JSON.createObjectNode().put("canAdd", pk.mayUse(uid, username));
			out.set("passkeys", arr);
			return ok(out.toString());
		} catch (Exception e) {
			log.error("passkey list failed for uid {}", uid, e);
			return error(500, "Your passkeys could not be loaded.");
		}
	}

	@RequestMapping(value = "/passkey/remove", method = RequestMethod.POST)
	public ResponseEntity<String> remove(HttpServletRequest request, HttpServletResponse response) {
		Guard g = guard(request, response, true);
		if (g.error != null) return g.error;
		String uid = UserTokenXpathHelper.getUserID(g.userTokenXml);
		try {
			boolean removed = Passkeys.get().store.remove(uid, String.valueOf(request.getParameter("id")));
			if (removed) log.info("Passkey removed by uid {}", uid);
			return removed ? ok("{\"ok\":true}") : error(404, "That passkey was not found.");
		} catch (Exception e) {
			log.error("passkey remove failed for uid {}", uid, e);
			return error(500, "The passkey could not be removed.");
		}
	}

	// ---------- helpers ----------

	private record Guard(String userTokenXml, ResponseEntity<String> error) {}

	private Guard guard(HttpServletRequest request, HttpServletResponse response, boolean needUser) {
		if (!Passkeys.enabled()) {
			return new Guard(null, ResponseEntity.notFound().build());
		}
		CookieManager.addSecurityHTTPHeaders(response);
		if (!SessionDao.instance.validCSRFToken(SessionDao.instance.getfromRequest_CSRFtoken(request))) {
			return new Guard(null, error(403, "This page has expired. Reload it and try again."));
		}
		if (!needUser) {
			return new Guard(null, null);
		}
		String xml = SessionDao.instance.findUserTokenXMLFromSession(request, response, new ExtendedModelMap());
		if (xml == null || UserTokenXpathHelper.getUserID(xml) == null || UserTokenXpathHelper.getUserName(xml) == null) {
			return new Guard(null, error(401, "Please sign in first."));
		}
		return new Guard(xml, null);
	}

	/** The address our own proxy saw: the LAST X-Forwarded-For entry (earlier ones are whatever the client sent). */
	static String clientIp(HttpServletRequest request) {
		String xff = request.getHeader("X-Forwarded-For");
		if (xff != null) {
			String[] parts = xff.split(",");
			for (int i = parts.length - 1; i >= 0; i--) {
				if (!parts[i].trim().isEmpty()) return parts[i].trim();
			}
		}
		return request.getRemoteAddr() == null ? "" : request.getRemoteAddr();
	}

	private static ObjectNode ceremony(Passkeys pk, String id, String type) throws Exception {
		String json = pk.takeCeremony(id);
		if (json == null) return null;
		ObjectNode state = (ObjectNode) JSON.readTree(json);
		return type.equals(state.path("type").asText()) ? state : null;
	}

	private static void release(WhydahServiceClient client, String userTokenXml) {
		if (userTokenXml == null) return;
		try {
			client.releaseUserToken(UserTokenXpathHelper.getUserTokenId(userTokenXml));
		} catch (Exception e) {
			log.warn("Could not release a refused passkey user token: {}", e.toString());
		}
	}

	static String displayName(String userTokenXml, String fallback) {
		String n = UserTokenXpathHelper.getRealName(userTokenXml);
		return n == null || n.isBlank() ? fallback : n.trim();
	}

	private static ResponseEntity<String> ok(String body) {
		return ResponseEntity.ok().header("Content-Type", JSON_TYPE).body(body);
	}

	private static ResponseEntity<String> error(int status, String message) {
		return ResponseEntity.status(status).header("Content-Type", JSON_TYPE)
				.body(JSON.createObjectNode().put("ok", false).put("error", message).toString());
	}
}
