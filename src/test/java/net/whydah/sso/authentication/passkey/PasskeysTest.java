package net.whydah.sso.authentication.passkey;

import org.junit.Test;

import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.*;

public class PasskeysTest {

	private static final String NORMAL_ROLES = "[{\"applicationId\":\"2215\",\"applicationName\":\"1881\",\"applicationRoleName\":\"INNDATA\",\"applicationRoleValue\":\"x\",\"organizationName\":\"1881\"}]";
	private static final String ADMIN_ROLES = "[{\"applicationId\":\"2219\",\"applicationName\":\"UAWA\",\"applicationRoleName\":\"WhydahUserAdmin\",\"applicationRoleValue\":\"1\",\"organizationName\":\"Whydah\"}]";

	/** Defaults (on), with a private in-memory H2 database instead of the file. */
	private static Properties on() {
		Properties p = new Properties();
		p.setProperty("passkey.db.url", "jdbc:h2:mem:pk-" + java.util.UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
		return p;
	}

	private static Properties off() {
		Properties p = on();
		p.setProperty("passkey.enabled", "false");
		return p;
	}

	private static Passkeys passkeys(Properties p, Passkeys.RoleLookup roles) {
		PasskeyConfig c = new PasskeyConfig(p, "https://sso.1881.no/sso/");
		return new Passkeys(c, new PasskeyStore(c), roles, () -> null);
	}

	// ---------- config ----------

	@Test
	public void onByDefaultWithTheEmbeddedStore() {
		PasskeyConfig c = new PasskeyConfig(new Properties(), "https://whydahdev.cantara.no/sso/");
		assertTrue(c.isOn());
		assertTrue(c.publicLoginOffered());
		assertTrue(c.allows("anna"));
		assertTrue(c.isEmbedded());
		assertEquals(PasskeyConfig.EMBEDDED_URL, c.dbUrl);
		assertEquals("Whydah", c.rpName);
	}

	@Test
	public void canBeSwitchedOff() {
		PasskeyConfig c = new PasskeyConfig(off(), "https://whydahdev.cantara.no/sso/");
		assertFalse(c.isOn());
		assertFalse(c.publicLoginOffered());
		assertFalse(c.allows("anna"));
	}

	@Test
	public void anExternalDatabaseIsNotEmbedded() {
		Properties p = new Properties();
		p.setProperty("passkey.db.url", "jdbc:postgresql://db.example/ssolwa_passkey");
		assertFalse(new PasskeyConfig(p, "https://whydahdev.cantara.no/sso/").isEmbedded());
	}

	@Test
	public void defaultsComeFromMyUri() {
		PasskeyConfig c = new PasskeyConfig(on(), "https://sso.1881.no/sso/");
		assertEquals("sso.1881.no", c.rpId);
		assertEquals(java.util.Set.of("https://sso.1881.no"), c.origins);
		PasskeyConfig local = new PasskeyConfig(on(), "http://localhost:9997/sso/");
		assertEquals("localhost", local.rpId);
		assertEquals(java.util.Set.of("http://localhost:9997"), local.origins);
	}

	@Test
	public void explicitRpIdAndOrigins() {
		Properties p = on();
		p.setProperty("passkey.rp.id", "sso.1881.no");
		p.setProperty("passkey.origin", "https://sso.1881.no, https://other.example");
		PasskeyConfig c = new PasskeyConfig(p, "https://sso-test.1881.no/sso/");
		assertEquals("sso.1881.no", c.rpId);
		assertEquals(2, c.origins.size());
		assertTrue(c.origins.contains("https://other.example"));
	}

	@Test
	public void allowlistLimitsUsersAndHidesPublicButton() {
		Properties p = on();
		p.setProperty("passkey.allowed.users", "91234567, 98765432");
		PasskeyConfig c = new PasskeyConfig(p, "https://sso.1881.no/sso/");
		assertTrue(c.allows("91234567"));
		assertTrue(c.allows("98765432"));
		assertFalse(c.allows("40000000"));
		assertFalse(c.allows(null));
		assertFalse(c.publicLoginOffered());
	}

	@Test
	public void noAllowlistMeansEveryone() {
		PasskeyConfig c = new PasskeyConfig(on(), "https://sso.1881.no/sso/");
		assertTrue(c.allows("40000000"));
		assertTrue(c.publicLoginOffered());
	}

	// ---------- admin gate ----------

	@Test
	public void adminRoleIsPasswordOnly() throws Exception {
		assertTrue(passkeys(on(), uid -> ADMIN_ROLES).isPasswordOnly("uid-1"));
		assertFalse(passkeys(on(), uid -> NORMAL_ROLES).isPasswordOnly("uid-1"));
		assertFalse(passkeys(on(), uid -> "[]").isPasswordOnly("uid-1"));
	}

	@Test
	public void passwordOnlyRolesAreConfigurable() throws Exception {
		Properties p = on();
		p.setProperty("passkey.password_only.roles", "INNDATA");
		assertTrue(passkeys(p, uid -> NORMAL_ROLES).isPasswordOnly("uid-1"));
		assertFalse(passkeys(p, uid -> ADMIN_ROLES).isPasswordOnly("uid-1"));
	}

	@Test(expected = IllegalStateException.class)
	public void uasWithoutAnswerFailsClosed() throws Exception {
		passkeys(on(), uid -> null).isPasswordOnly("uid-1");
	}

	@Test
	public void mayUseRefusesAdminsAndUasFailures() {
		assertTrue(passkeys(on(), uid -> NORMAL_ROLES).mayUse("uid-1", "91234567"));
		assertFalse(passkeys(on(), uid -> ADMIN_ROLES).mayUse("uid-1", "91234567"));
		assertFalse(passkeys(on(), uid -> null).mayUse("uid-1", "91234567"));
		assertFalse(passkeys(on(), uid -> { throw new RuntimeException("UAS down"); }).mayUse("uid-1", "91234567"));
	}

	@Test
	public void mayUseRespectsAllowlistAndFlag() {
		Properties p = on();
		p.setProperty("passkey.allowed.users", "91234567");
		assertTrue(passkeys(p, uid -> NORMAL_ROLES).mayUse("uid-1", "91234567"));
		assertFalse(passkeys(p, uid -> NORMAL_ROLES).mayUse("uid-2", "40000000"));
		assertFalse(passkeys(off(), uid -> NORMAL_ROLES).mayUse("uid-1", "91234567"));
	}

	// ---------- ceremonies ----------

	@Test
	public void ceremonyIsAnsweredOnce() {
		Passkeys pk = passkeys(on(), uid -> NORMAL_ROLES);
		pk.putCeremony("c1", "{\"type\":\"login\"}");
		assertEquals("{\"type\":\"login\"}", pk.takeCeremony("c1"));
		assertNull(pk.takeCeremony("c1"));
		assertNull(pk.takeCeremony(null));
		assertNull(pk.takeCeremony("unknown"));
	}

	@Test
	public void ceremonyUsesSharedMapWhenItHasTheEntry() {
		ConcurrentMap<String, String> shared = new ConcurrentHashMap<>();
		PasskeyConfig c = new PasskeyConfig(on(), "https://sso.1881.no/sso/");
		Passkeys pk = new Passkeys(c, new PasskeyStore(c), uid -> NORMAL_ROLES, () -> shared);
		shared.put("from-other-node", "{\"type\":\"register\"}");
		assertEquals("{\"type\":\"register\"}", pk.takeCeremony("from-other-node"));
		assertFalse(shared.containsKey("from-other-node"));
	}

	// ---------- database down ----------

	@Test
	public void unreachableDatabaseHidesPasskeysQuickly() {
		Properties p = new Properties();
		p.setProperty("passkey.db.url", "jdbc:postgresql://127.0.0.1:1/none");
		Passkeys pk = passkeys(p, uid -> NORMAL_ROLES);
		assertTrue(pk.store.available());
		long t0 = System.currentTimeMillis();
		try {
			pk.store.count("uid-1");
			fail("expected the store to be unavailable");
		} catch (IllegalStateException expected) {
			// no driver here, or port 1 refusing: either way at once
		}
		assertTrue("must fail fast", System.currentTimeMillis() - t0 < 5_000);
		assertFalse(pk.store.available());
		assertFalse(pk.mayUse("uid-1", "91234567"));
		// while backing off, the database is not contacted at all
		long t1 = System.currentTimeMillis();
		try {
			pk.store.count("uid-1");
			fail();
		} catch (IllegalStateException expected) {
		}
		assertTrue(System.currentTimeMillis() - t1 < 100);
	}

	// ---------- rate limiter ----------

	@Test
	public void rateLimiterWindow() {
		AtomicLong now = new AtomicLong(1_000_000);
		PasskeyRateLimiter l = new PasskeyRateLimiter(3, 60_000, now::get);
		assertTrue(l.tryAcquire("1.2.3.4"));
		assertTrue(l.tryAcquire("1.2.3.4"));
		assertFalse(l.isBlocked("1.2.3.4"));
		assertTrue(l.tryAcquire("1.2.3.4"));
		assertTrue(l.isBlocked("1.2.3.4"));
		assertFalse(l.tryAcquire("1.2.3.4"));
		assertTrue(l.tryAcquire("5.6.7.8"));
		now.addAndGet(60_000);
		assertFalse(l.isBlocked("1.2.3.4"));
		assertTrue(l.tryAcquire("1.2.3.4"));
		l.reset("5.6.7.8");
		assertFalse(l.isBlocked("5.6.7.8"));
	}

	// ---------- device names ----------

	@Test
	public void deviceNames() {
		assertEquals("iPhone", Passkeys.deviceName("Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X)"));
		assertEquals("Android", Passkeys.deviceName("Mozilla/5.0 (Linux; Android 15; Pixel 9)"));
		assertEquals("Mac", Passkeys.deviceName("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7)"));
		assertEquals("Windows PC", Passkeys.deviceName("Mozilla/5.0 (Windows NT 10.0; Win64; x64)"));
		assertEquals("Passkey", Passkeys.deviceName(null));
	}
}
