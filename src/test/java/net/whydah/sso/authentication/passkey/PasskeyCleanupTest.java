package net.whydah.sso.authentication.passkey;

import com.yubico.webauthn.data.ByteArray;
import net.whydah.sso.authentication.passkey.PasskeyCleanup.Existence;
import org.junit.Before;
import org.junit.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PasskeyCleanupTest {

	private PasskeyStore store;
	private PasskeyConfig config;
	private final Map<String, Existence> uas = new HashMap<>();

	@Before
	public void setUp() {
		Properties p = new Properties();
		p.setProperty("passkey.db.url", "jdbc:h2:mem:cleanup-" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
		config = new PasskeyConfig(p, "https://whydahdev.cantara.no/sso/");
		store = new PasskeyStore(config);
	}

	private void user(String uid, Existence e, int passkeys) {
		ByteArray h = store.userHandle(uid, "name-" + uid);
		for (int i = 0; i < passkeys; i++) {
			store.add(uid, h, new ByteArray((uid + "-" + i).getBytes()), new ByteArray(new byte[]{1}), 0, "Mac");
		}
		uas.put(uid, e);
	}

	private PasskeyCleanup cleanup() {
		return new PasskeyCleanup(store, uid -> uas.getOrDefault(uid, Existence.UNKNOWN));
	}

	@Test
	public void removesOnlyUsersUasSaysAreGone() {
		user("deleted", Existence.GONE, 2);
		user("alive", Existence.EXISTS, 1);
		user("uas-down", Existence.UNKNOWN, 1);
		PasskeyCleanup.Result r = cleanup().runOnce();
		assertEquals(3, r.checked());
		assertEquals(1, r.removedUsers());
		assertEquals(1, r.unknown());
		assertFalse(r.refused());
		assertEquals(0, store.count("deleted"));
		assertFalse("the user row goes too", store.allUids().contains("deleted"));
		assertEquals(1, store.count("alive"));
		assertEquals("an outage keeps the passkeys", 1, store.count("uas-down"));
	}

	@Test
	public void aLookupThatThrowsKeepsEverything() {
		user("a", Existence.GONE, 1);
		PasskeyCleanup c = new PasskeyCleanup(store, uid -> { throw new RuntimeException("UAS down"); });
		assertEquals(0, c.runOnce().removedUsers());
		assertEquals(1, store.count("a"));
	}

	@Test
	public void aWaveOfGoneAnswersDeletesNothing() {
		for (int i = 0; i < 5; i++) user("u" + i, Existence.GONE, 1);
		user("ok", Existence.EXISTS, 1);
		PasskeyCleanup.Result r = cleanup().runOnce();
		assertTrue(r.refused());
		assertEquals(0, r.removedUsers());
		for (int i = 0; i < 5; i++) assertEquals(1, store.count("u" + i));
	}

	@Test
	public void aFewGoneAmongManyAreRemoved() {
		for (int i = 0; i < 4; i++) user("gone" + i, Existence.GONE, 1);
		for (int i = 0; i < 6; i++) user("alive" + i, Existence.EXISTS, 1);
		PasskeyCleanup.Result r = cleanup().runOnce();
		assertFalse(r.refused());
		assertEquals(4, r.removedUsers());
		assertEquals(6, store.allUids().size());
	}

	@Test
	public void signInByADeletedUserRemovesTheirPasskeysAtOnce() {
		user("deleted", Existence.GONE, 1);
		user("alive", Existence.EXISTS, 1);
		user("uas-down", Existence.UNKNOWN, 1);
		Passkeys pk = new Passkeys(config, store, uid -> "[]", () -> null);
		pk.setUserLookup(uid -> uas.getOrDefault(uid, Existence.UNKNOWN));
		assertTrue(pk.removeIfUserDeleted("deleted"));
		assertEquals(0, store.count("deleted"));
		assertFalse(pk.removeIfUserDeleted("alive"));
		assertFalse(pk.removeIfUserDeleted("uas-down"));
		assertEquals(1, store.count("alive"));
		assertEquals(1, store.count("uas-down"));
	}

	@Test
	public void intervalSetting() {
		assertEquals(360, config.cleanupIntervalMinutes);
		Properties p = new Properties();
		p.setProperty("passkey.cleanup.interval_minutes", "0");
		assertEquals(0, new PasskeyConfig(p, "https://x/sso/").cleanupIntervalMinutes);
		p.setProperty("passkey.cleanup.interval_minutes", "junk");
		assertEquals(360, new PasskeyConfig(p, "https://x/sso/").cleanupIntervalMinutes);
	}
}
