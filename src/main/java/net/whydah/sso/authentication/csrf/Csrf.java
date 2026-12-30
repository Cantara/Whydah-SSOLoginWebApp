package net.whydah.sso.authentication.csrf;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Properties;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.hazelcast.map.IMap;

import net.whydah.sso.config.AppConfig;
import net.whydah.sso.utils.HazelcastMapHelper;

/**
 * Where the rest of SSOLoginWebApp gets and checks CSRF tokens. {@link CsrfFilter} puts the browser's binding
 * value here for the length of each request, so {@code SessionDao.getCSRFtoken()} and
 * {@code SessionDao.validCSRFToken(..)} keep their signatures and every existing caller is bound to the browser.
 *
 * <p>Settings (ssologinwebapp properties):
 * <ul>
 * <li>{@code csrf.token.lifetime.minutes}: how long a token is accepted. Default 30.</li>
 * <li>{@code csrf.secret}: base64 of at least 32 bytes, the same on every node. Optional. Without it the nodes
 * share a random key through the Hazelcast map {@code csrf_key_map}: that works whenever the nodes form a
 * Hazelcast cluster. Nodes that run standalone each make their own key, and a token is then only accepted by
 * the node that issued it.</li>
 * </ul>
 */
public final class Csrf {

	private static final Logger log = LoggerFactory.getLogger(Csrf.class);
	static final int DEFAULT_LIFETIME_MINUTES = 30;
	private static final ThreadLocal<String> BINDING = new ThreadLocal<>();
	private static volatile CsrfTokens tokens;

	private Csrf() {
	}

	/** A token for the browser making the current request, or "" (never valid) outside a request. */
	public static String issue() {
		String binding = BINDING.get();
		if (!CsrfTokens.isWellFormedBinding(binding)) {
			log.warn("CSRF token asked for outside a browser request; returning an empty (invalid) token");
			return "";
		}
		return tokens().issue(binding);
	}

	/** True when {@code token} was issued to the browser making the current request and has not expired. */
	public static boolean isValid(String token) {
		return tokens().isValid(token, BINDING.get());
	}

	static void bind(String binding) {
		BINDING.set(binding);
	}

	static void unbind() {
		BINDING.remove();
	}

	/** For tests. */
	static void use(CsrfTokens t) {
		tokens = t;
	}

	static CsrfTokens tokens() {
		CsrfTokens t = tokens;
		if (t == null) {
			synchronized (Csrf.class) {
				if (tokens == null) {
					tokens = fromConfig();
				}
				t = tokens;
			}
		}
		return t;
	}

	private static CsrfTokens fromConfig() {
		Properties p = new Properties();
		try {
			p = AppConfig.readProperties();
		} catch (Exception e) {
			log.warn("Could not read properties for CSRF settings, using defaults: {}", e.toString());
		}
		int minutes = DEFAULT_LIFETIME_MINUTES;
		try {
			minutes = Integer.parseInt(p.getProperty("csrf.token.lifetime.minutes", "" + DEFAULT_LIFETIME_MINUTES).trim());
		} catch (NumberFormatException e) {
			log.warn("csrf.token.lifetime.minutes is not a number, using {}", DEFAULT_LIFETIME_MINUTES);
		}
		if (minutes < 1) {
			minutes = DEFAULT_LIFETIME_MINUTES;
		}
		byte[] key = null;
		String secret = p.getProperty("csrf.secret", "").trim();
		if (!secret.isEmpty()) {
			try {
				key = Base64.getDecoder().decode(secret);
			} catch (IllegalArgumentException e) {
				key = null;
			}
			if (key == null || key.length < 32) {
				log.error("csrf.secret must be base64 of at least 32 bytes; ignoring it");
				key = null;
			} else {
				log.info("CSRF tokens: key from csrf.secret, lifetime {} minutes", minutes);
			}
		}
		if (key == null) {
			try {
				@SuppressWarnings("unchecked")
				IMap<String, String> m = HazelcastMapHelper.register("csrf_key_map");
				String fresh = CsrfTokens.randomUrlSafe(48);
				String shared = m.putIfAbsent("hmac-key-v1", fresh);
				key = (shared != null ? shared : fresh).getBytes(StandardCharsets.US_ASCII);
				log.info("CSRF tokens: key shared through Hazelcast ({}), lifetime {} minutes",
						shared != null ? "joined an existing one" : "made a new one", minutes);
			} catch (RuntimeException | LinkageError e) {
				key = CsrfTokens.randomUrlSafe(48).getBytes(StandardCharsets.US_ASCII);
				log.warn("CSRF tokens: Hazelcast unavailable ({}), using a key for this node only", e.toString());
			}
		}
		return new CsrfTokens(key, Duration.ofMinutes(minutes), Clock.systemUTC());
	}
}
