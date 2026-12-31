package net.whydah.sso.authentication.csrf;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * CSRF tokens bound to one browser.
 *
 * <p>Every browser gets a random binding value in an HttpOnly cookie (see {@link CsrfFilter}). A token is
 * {@code <issued-at millis, base 36>.<HMAC-SHA256(key, "v1|" + binding + "|" + issued-at)>}, so it is only valid
 * together with the cookie of the browser it was issued to, and only for {@link #lifetime()}.
 *
 * <p>Nothing is stored per token: validating needs only the key and the cookie. That means there is nothing to
 * clean up, and every node that has the same key accepts the token (see {@link Csrf} for where the key comes from).
 * A token may be used more than once within its lifetime, by the same browser only, so the back button, a second
 * tab and the passkey calls on one page keep working.
 */
public final class CsrfTokens {

	private static final String VERSION = "v1";
	/** Clock skew tolerated between nodes for a token issued "in the future". */
	private static final long MAX_SKEW_MS = 60_000;
	private static final SecureRandom RANDOM = new SecureRandom();

	private final byte[] key;
	private final Duration lifetime;
	private final Clock clock;

	public CsrfTokens(byte[] key, Duration lifetime, Clock clock) {
		if (key == null || key.length < 32) {
			throw new IllegalArgumentException("CSRF key must be at least 32 bytes");
		}
		if (lifetime == null || lifetime.isNegative() || lifetime.isZero()) {
			throw new IllegalArgumentException("CSRF token lifetime must be positive");
		}
		this.key = key.clone();
		this.lifetime = lifetime;
		this.clock = clock;
	}

	public Duration lifetime() {
		return lifetime;
	}

	/** A new random binding value for a browser's cookie: 32 random bytes, base64url without padding. */
	public static String newBinding() {
		return randomUrlSafe(32);
	}

	public static String randomUrlSafe(int bytes) {
		byte[] b = new byte[bytes];
		RANDOM.nextBytes(b);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
	}

	/** A binding value we issued ourselves looks like this; anything else in the cookie is ignored. */
	public static boolean isWellFormedBinding(String binding) {
		return binding != null && binding.matches("[A-Za-z0-9_-]{43}");
	}

	/** A token for the browser holding {@code binding}. */
	public String issue(String binding) {
		if (!isWellFormedBinding(binding)) {
			throw new IllegalArgumentException("no valid browser binding");
		}
		String issuedAt = Long.toString(clock.millis(), 36);
		return issuedAt + "." + mac(binding, issuedAt);
	}

	/** True only for a well-formed, unexpired token issued with this key to the browser holding {@code binding}. */
	public boolean isValid(String token, String binding) {
		if (token == null || !isWellFormedBinding(binding)) {
			return false;
		}
		int dot = token.indexOf('.');
		if (dot <= 0 || dot != token.lastIndexOf('.') || token.length() > 128) {
			return false;
		}
		String issuedAt = token.substring(0, dot);
		long issued;
		try {
			issued = Long.parseLong(issuedAt, 36);
		} catch (NumberFormatException e) {
			return false;
		}
		long now = clock.millis();
		if (issued > now + MAX_SKEW_MS || now - issued > lifetime.toMillis()) {
			return false;
		}
		byte[] expected = mac(binding, issuedAt).getBytes(StandardCharsets.US_ASCII);
		byte[] given = token.substring(dot + 1).getBytes(StandardCharsets.US_ASCII);
		return MessageDigest.isEqual(expected, given);
	}

	private String mac(String binding, String issuedAt) {
		try {
			Mac m = Mac.getInstance("HmacSHA256");
			m.init(new SecretKeySpec(key, "HmacSHA256"));
			byte[] sig = m.doFinal((VERSION + "|" + binding + "|" + issuedAt).getBytes(StandardCharsets.US_ASCII));
			return Base64.getUrlEncoder().withoutPadding().encodeToString(sig);
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException("HmacSHA256 unavailable", e);
		}
	}
}
