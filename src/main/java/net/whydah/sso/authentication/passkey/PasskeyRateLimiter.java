package net.whydah.sso.authentication.passkey;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.LongSupplier;

/**
 * Fixed-window counter per key (client IP), kept on this node only. Used to slow down guessing at
 * passkey sign-in and to stop anyone flooding the challenge store. Per node is enough: an attacker
 * spread over several SSOLWA nodes gets at most that many times the limit.
 */
final class PasskeyRateLimiter {
	private final int max;
	private final long windowMillis;
	private final LongSupplier clock;
	private final ConcurrentMap<String, long[]> windows = new ConcurrentHashMap<>();

	PasskeyRateLimiter(int max, long windowMillis) {
		this(max, windowMillis, System::currentTimeMillis);
	}

	PasskeyRateLimiter(int max, long windowMillis, LongSupplier clock) {
		this.max = max;
		this.windowMillis = windowMillis;
		this.clock = clock;
	}

	/** Counts one event for the key; false when the key is already over the limit in this window. */
	boolean tryAcquire(String key) {
		long now = clock.getAsLong();
		if (windows.size() > 50_000) {
			windows.entrySet().removeIf(e -> now - e.getValue()[0] >= windowMillis);
		}
		long[] w = windows.compute(key == null ? "" : key, (k, cur) -> {
			if (cur == null || now - cur[0] >= windowMillis) {
				return new long[]{now, 1};
			}
			cur[1]++;
			return cur;
		});
		return w[1] <= max;
	}

	/** True when the key has used up its window, without counting anything. */
	boolean isBlocked(String key) {
		long[] w = windows.get(key == null ? "" : key);
		return w != null && clock.getAsLong() - w[0] < windowMillis && w[1] >= max;
	}

	void reset(String key) {
		windows.remove(key == null ? "" : key);
	}
}
