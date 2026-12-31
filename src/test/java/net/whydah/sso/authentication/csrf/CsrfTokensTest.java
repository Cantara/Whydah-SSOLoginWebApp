package net.whydah.sso.authentication.csrf;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;

import org.junit.Test;

public class CsrfTokensTest {

	static final byte[] KEY = new byte[32];
	static {
		Arrays.fill(KEY, (byte) 7);
	}

	/** A clock the test can move. */
	static final class MovableClock extends Clock {
		long millis = 1_798_650_000_000L;
		@Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
		@Override public Clock withZone(java.time.ZoneId z) { return this; }
		@Override public Instant instant() { return Instant.ofEpochMilli(millis); }
		@Override public long millis() { return millis; }
	}

	private final MovableClock clock = new MovableClock();
	private final CsrfTokens tokens = new CsrfTokens(KEY, Duration.ofMinutes(30), clock);
	private final String browserA = CsrfTokens.newBinding();
	private final String browserB = CsrfTokens.newBinding();

	@Test
	public void sameBrowserIsAccepted() {
		assertTrue(tokens.isValid(tokens.issue(browserA), browserA));
	}

	@Test
	public void tokenFromBrowserAIsRefusedForBrowserB() {
		assertFalse(tokens.isValid(tokens.issue(browserA), browserB));
	}

	@Test
	public void missingOrMalformedIsRefused() {
		String t = tokens.issue(browserA);
		assertFalse("no token", tokens.isValid(null, browserA));
		assertFalse("empty token", tokens.isValid("", browserA));
		assertFalse("no cookie", tokens.isValid(t, null));
		assertFalse("garbage cookie", tokens.isValid(t, "not-a-binding"));
		assertFalse("old UUID-style token", tokens.isValid("3f2b6a2e-8a8b-4c1e-9d0a-1b2c3d4e5f60", browserA));
		assertFalse("no signature", tokens.isValid(t.substring(0, t.indexOf('.') + 1), browserA));
		assertFalse("two dots", tokens.isValid(t + ".x", browserA));
	}

	@Test
	public void tamperedIsRefused() {
		String t = tokens.issue(browserA);
		char last = t.charAt(t.length() - 1);
		assertFalse("signature changed", tokens.isValid(t.substring(0, t.length() - 1) + (last == 'A' ? 'B' : 'A'), browserA));
		String later = Long.toString(clock.millis() + 1000, 36);
		assertFalse("time changed", tokens.isValid(later + t.substring(t.indexOf('.')), browserA));
	}

	@Test
	public void expiresAfterTheLifetime() {
		String t = tokens.issue(browserA);
		clock.millis += Duration.ofMinutes(29).toMillis();
		assertTrue("still valid at 29 minutes", tokens.isValid(t, browserA));
		clock.millis += Duration.ofMinutes(2).toMillis();
		assertFalse("expired at 31 minutes", tokens.isValid(t, browserA));
	}

	@Test
	public void tokenFromTheFutureIsRefusedBeyondOneMinuteOfSkew() {
		clock.millis += Duration.ofMinutes(5).toMillis();
		String t = tokens.issue(browserA);
		clock.millis -= Duration.ofMinutes(5).toMillis();
		assertFalse(tokens.isValid(t, browserA));
		clock.millis += Duration.ofMinutes(4).toMillis() + 30_000;
		assertTrue("30 s ahead is tolerated", tokens.isValid(t, browserA));
	}

	@Test
	public void reusableWithinLifetimeByTheSameBrowser() {
		String t = tokens.issue(browserA);
		assertTrue(tokens.isValid(t, browserA));
		assertTrue("second use, e.g. back button or a second passkey call", tokens.isValid(t, browserA));
	}

	@Test
	public void anotherNodeWithTheSameKeyAcceptsAndOneWithAnotherKeyRefuses() {
		String t = tokens.issue(browserA);
		assertTrue(new CsrfTokens(KEY.clone(), Duration.ofMinutes(30), clock).isValid(t, browserA));
		byte[] other = KEY.clone();
		other[0] = 8;
		assertFalse(new CsrfTokens(other, Duration.ofMinutes(30), clock).isValid(t, browserA));
	}

	@Test
	public void bindingsAreRandomAndWellFormed() {
		assertTrue(CsrfTokens.isWellFormedBinding(browserA));
		assertFalse(browserA.equals(browserB));
		assertEquals(43, browserA.length());
	}

	@Test(expected = IllegalArgumentException.class)
	public void shortKeyIsRejected() {
		new CsrfTokens(new byte[16], Duration.ofMinutes(30), clock);
	}
}
