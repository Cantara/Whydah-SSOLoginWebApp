package net.whydah.sso.authentication.passkey;

import com.yubico.webauthn.data.ByteArray;
import org.junit.Before;
import org.junit.Test;

import java.util.Properties;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PasskeyOfferTest {
	private static final String NORMAL = "[{\"applicationId\":\"2212\",\"applicationName\":\"Whydah\",\"applicationRoleName\":\"PW_SET\",\"applicationRoleValue\":\"true\",\"organizationName\":\"Whydah\"}]";
	private static final String ADMIN = "[{\"applicationId\":\"2219\",\"applicationName\":\"UAWA\",\"applicationRoleName\":\"WhydahUserAdmin\",\"applicationRoleValue\":\"1\",\"organizationName\":\"Whydah\"}]";

	private PasskeyConfig config;
	private PasskeyStore store;

	@Before
	public void setUp() {
		Properties p = new Properties();
		p.setProperty("passkey.db.url", "jdbc:h2:mem:offer-" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
		config = new PasskeyConfig(p, "https://whydahdev.cantara.no/sso/");
		store = new PasskeyStore(config);
	}

	private Passkeys pk(String roles) {
		return new Passkeys(config, store, uid -> roles, () -> null);
	}

	@Test
	public void offeredToAPersonWithoutAPasskey() {
		assertTrue(PasskeyOffer.shouldOffer(pk(NORMAL), "uid-1", "anna", false));
	}

	@Test
	public void notOfferedAfterNotNow() {
		assertFalse(PasskeyOffer.shouldOffer(pk(NORMAL), "uid-1", "anna", true));
	}

	@Test
	public void notOfferedToAdmins() {
		assertFalse(PasskeyOffer.shouldOffer(pk(ADMIN), "uid-1", "useradmin", false));
	}

	@Test
	public void notOfferedWhenUasCannotSay() {
		assertFalse(PasskeyOffer.shouldOffer(pk(null), "uid-1", "anna", false));
	}

	@Test
	public void notOfferedToSomeoneWhoAlreadyHasOne() {
		ByteArray h = store.userHandle("uid-1", "anna");
		store.add("uid-1", h, new ByteArray(new byte[]{7}), new ByteArray(new byte[]{1}), 0, "iPhone");
		assertFalse(PasskeyOffer.shouldOffer(pk(NORMAL), "uid-1", "anna", false));
	}

	@Test
	public void notOfferedWhenOffOrOutsideTheAllowlist() {
		Properties p = new Properties();
		p.setProperty("passkey.db.url", "jdbc:h2:mem:offer-" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
		p.setProperty("passkey.allowed.users", "bob");
		PasskeyConfig c = new PasskeyConfig(p, "https://whydahdev.cantara.no/sso/");
		assertFalse(PasskeyOffer.shouldOffer(new Passkeys(c, new PasskeyStore(c), uid -> NORMAL, () -> null), "uid-1", "anna", false));
		assertFalse(PasskeyOffer.shouldOffer(pk(NORMAL), null, "anna", false));
	}

	@Test
	public void continueGoesThroughLoginForAFreshTicket() {
		assertEquals("/sso/login?redirectURI=welcome", PasskeyOffer.continueUrl(null));
		assertEquals("/sso/login?redirectURI=welcome", PasskeyOffer.continueUrl(" "));
		assertEquals("/sso/login?redirectURI=https%3A%2F%2Fwhydahdev.cantara.no%2Fpqc%2Fcallback%3Fa%3D1%26b%3D2",
				PasskeyOffer.continueUrl("https://whydahdev.cantara.no/pqc/callback?a=1&b=2"));
	}
}
