package net.whydah.sso.authentication.passkey;

import com.yubico.webauthn.RelyingParty;
import com.yubico.webauthn.data.RelyingPartyIdentity;
import net.whydah.sso.config.AppConfig;
import net.whydah.sso.dao.SessionDao;
import net.whydah.sso.user.mappers.UserRoleMapper;
import net.whydah.sso.user.types.UserApplicationRoleEntry;
import net.whydah.sso.utils.HazelcastMapHelper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Passkey (WebAuthn) wiring, ported from the 1881 SSO. Built lazily on first use.
 * Ceremony state (the challenge we sent) lives for 5 minutes in Hazelcast, shared by the SSOLWA nodes,
 * and is used once; if Hazelcast is not available it falls back to this node's memory.
 */
public final class Passkeys {
	private static final Logger log = LoggerFactory.getLogger(Passkeys.class);
	static final long CEREMONY_SECONDS = 300;

	/** Looks up a user's roles in UAS by uid; returns the roles JSON, or null if UAS did not answer. */
	interface RoleLookup {
		String rolesJson(String uid) throws Exception;
	}

	private static volatile Passkeys instance;

	final PasskeyConfig config;
	final PasskeyStore store;
	final RelyingParty rp;
	final PasskeyRateLimiter loginFailures = new PasskeyRateLimiter(10, TimeUnit.MINUTES.toMillis(10));
	final PasskeyRateLimiter ceremonyStarts = new PasskeyRateLimiter(30, TimeUnit.MINUTES.toMillis(1));
	private final RoleLookup roles;
	private volatile PasskeyCleanup.UserLookup users = uid -> PasskeyCleanup.Existence.UNKNOWN;
	private final Supplier<ConcurrentMap<String, String>> sharedMap;
	private final ConcurrentMap<String, String> localCeremonies = new ConcurrentHashMap<>();
	private volatile ConcurrentMap<String, String> sharedCeremonies;

	Passkeys(PasskeyConfig config, PasskeyStore store, RoleLookup roles, Supplier<ConcurrentMap<String, String>> sharedMap) {
		this.config = config;
		this.store = store;
		this.roles = roles;
		this.sharedMap = sharedMap;
		this.rp = RelyingParty.builder()
				.identity(RelyingPartyIdentity.builder().id(config.rpId).name(config.rpName).build())
				.credentialRepository(store)
				.origins(config.origins)
				.build();
	}

	public static Passkeys get() {
		if (instance == null) {
			synchronized (Passkeys.class) {
				if (instance == null) {
					Properties p;
					try {
						p = AppConfig.readProperties();
					} catch (Exception e) {
						throw new IllegalStateException("passkey config unreadable", e);
					}
					PasskeyConfig c = new PasskeyConfig(p, p.getProperty("myuri"));
					instance = new Passkeys(c, new PasskeyStore(c), SessionDao.instance::getUserRolesJsonByUid, Passkeys::hazelcastCeremonies);
					instance.users = Passkeys::existsInUas;
					if (c.enabled) {
						new PasskeyCleanup(instance.store, instance.users).start(c.cleanupIntervalMinutes);
					}
					log.info("Passkeys: enabled={} rpId={} origins={} allowlist={} store={}", c.enabled, c.rpId, c.origins,
							c.allowedUsers.size(), c.isEmbedded() ? "embedded" : "external");
				}
			}
		}
		return instance;
	}

	/** For tests: how this instance asks UAS whether a user still exists. */
	void setUserLookup(PasskeyCleanup.UserLookup lookup) {
		this.users = lookup;
	}

	/**
	 * At passkey sign-in: if UAS says definitely that this user no longer exists, remove their passkeys now
	 * and return true. Any other answer returns false and changes nothing. Never throws.
	 */
	boolean removeIfUserDeleted(String uid) {
		try {
			if (users.check(uid) == PasskeyCleanup.Existence.GONE) {
				int n = store.removeUser(uid);
				log.info("Passkey sign-in by a deleted user (uid {}): removed {} passkey(s)", uid, n);
				return true;
			}
		} catch (RuntimeException e) {
			log.warn("Deleted-user check failed for uid {}: {}", uid, e.toString());
		}
		return false;
	}

	/** UAS 404 with code 8005 = gone; 200 = exists; anything else = unknown. */
	private static PasskeyCleanup.Existence existsInUas(String uid) {
		try {
			int[] status = new int[1];
			String body = SessionDao.instance.getUserIdentityRaw(uid, status);
			if (status[0] == 200) return PasskeyCleanup.Existence.EXISTS;
			if (status[0] == 404 && body != null && body.contains("8005")) return PasskeyCleanup.Existence.GONE;
		} catch (Exception e) {
			log.debug("UAS user lookup failed for uid {}: {}", uid, e.toString());
		}
		return PasskeyCleanup.Existence.UNKNOWN;
	}

	/** Turned on and the store is not known to be down. Never throws. */
	public static boolean enabled() {
		try {
			Passkeys pk = get();
			return pk.config.isOn() && pk.store.available();
		} catch (RuntimeException e) {
			return false;
		}
	}

	/** Should the public sign-in page show passkey sign-in? False while an allowlist is in force. Never throws. */
	public static boolean publicLoginOffered() {
		try {
			Passkeys pk = get();
			return pk.config.publicLoginOffered() && pk.store.available();
		} catch (RuntimeException e) {
			return false;
		}
	}

	/** May this signed-in user add and use passkeys? Off, not allowlisted or an admin account = no. Never throws. */
	public boolean mayUse(String uid, String username) {
		try {
			return config.allows(username) && store.available() && !isPasswordOnly(uid);
		} catch (Exception e) {
			log.warn("Passkey eligibility check failed for uid {}; treating as not allowed: {}", uid, e.toString());
			return false;
		}
	}

	/**
	 * True for an account holding a role in passkey.password_only.roles (default WhydahUserAdmin).
	 * Asked of UAS by uid, so it does not depend on which roles a token happens to carry.
	 * Throws when UAS cannot answer, so callers refuse (fail closed).
	 */
	boolean isPasswordOnly(String uid) throws Exception {
		if (uid == null || uid.isBlank()) {
			throw new IllegalArgumentException("no uid");
		}
		String json = roles.rolesJson(uid);
		if (json == null) {
			throw new IllegalStateException("UAS did not return roles for uid " + uid);
		}
		for (UserApplicationRoleEntry e : UserRoleMapper.fromJsonAsList(json)) {
			if (e.getRoleName() != null && config.passwordOnlyRoles().contains(e.getRoleName().trim())) {
				return true;
			}
		}
		return false;
	}

	// ---------- ceremonies: each challenge lives 5 minutes and is answered once ----------

	void putCeremony(String id, String json) {
		ConcurrentMap<String, String> shared = shared();
		if (shared instanceof com.hazelcast.map.IMap<String, String> m) {
			try {
				m.put(id, json, CEREMONY_SECONDS, TimeUnit.SECONDS);
				return;
			} catch (RuntimeException e) {
				log.warn("Passkey ceremony not stored in Hazelcast, using local memory: {}", e.toString());
			}
		}
		pruneLocal();
		localCeremonies.put(id, System.currentTimeMillis() + "|" + json);
	}

	String takeCeremony(String id) {
		if (id == null || id.isBlank()) {
			return null;
		}
		ConcurrentMap<String, String> shared = shared();
		if (shared != null) {
			try {
				String v = shared.remove(id);
				if (v != null) {
					return v;
				}
			} catch (RuntimeException e) {
				log.warn("Passkey ceremony lookup in Hazelcast failed: {}", e.toString());
			}
		}
		String v = localCeremonies.remove(id);
		if (v == null) {
			return null;
		}
		int bar = v.indexOf('|');
		long created = Long.parseLong(v.substring(0, bar));
		return System.currentTimeMillis() - created > CEREMONY_SECONDS * 1000 ? null : v.substring(bar + 1);
	}

	private void pruneLocal() {
		long cutoff = System.currentTimeMillis() - CEREMONY_SECONDS * 1000;
		localCeremonies.entrySet().removeIf(e -> Long.parseLong(e.getValue().substring(0, e.getValue().indexOf('|'))) < cutoff);
	}

	private ConcurrentMap<String, String> shared() {
		if (sharedCeremonies == null && sharedMap != null) {
			try {
				sharedCeremonies = sharedMap.get();
			} catch (Throwable t) {
				log.debug("Passkey ceremonies: shared map not available: {}", t.toString());
			}
		}
		return sharedCeremonies;
	}

	@SuppressWarnings("unchecked")
	private static ConcurrentMap<String, String> hazelcastCeremonies() {
		return HazelcastMapHelper.register("passkeyCeremonies");
	}

	/** A short device label from the User-Agent, for the "Your passkeys" list. */
	static String deviceName(String ua) {
		if (ua == null) return "Passkey";
		if (ua.contains("iPhone")) return "iPhone";
		if (ua.contains("iPad")) return "iPad";
		if (ua.contains("Android")) return "Android";
		if (ua.contains("Macintosh") || ua.contains("Mac OS X")) return "Mac";
		if (ua.contains("Windows")) return "Windows PC";
		if (ua.contains("CrOS")) return "Chromebook";
		if (ua.contains("Linux")) return "Linux PC";
		return "Passkey";
	}
}
