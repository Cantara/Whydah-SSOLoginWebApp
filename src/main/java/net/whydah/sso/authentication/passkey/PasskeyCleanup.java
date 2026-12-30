package net.whydah.sso.authentication.passkey;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Removes the passkeys of users that no longer exist. Users are deleted in other services (UAS, UAWA), so
 * this node finds out by asking UAS, every passkey.cleanup.interval_minutes (default 360, 0 = off).
 *
 * A user's passkeys are deleted only on a DEFINITE "no such user" (UAS 404 with code 8005). Any other
 * answer - an outage, a timeout, a 500, a bare 404 from a wrong address - keeps them and asks again next round.
 * If a round sees more than half of the users (and more than 3) as gone, it deletes nothing and logs an
 * error: that looks like a broken lookup, not a wave of deletions.
 */
final class PasskeyCleanup {
	private static final Logger log = LoggerFactory.getLogger(PasskeyCleanup.class);

	enum Existence { EXISTS, GONE, UNKNOWN }

	/** Does this uid still exist in UAS? */
	interface UserLookup {
		Existence check(String uid);
	}

	record Result(int checked, int gone, int unknown, int removedUsers, boolean refused) {}

	private final PasskeyStore store;
	private final UserLookup users;

	PasskeyCleanup(PasskeyStore store, UserLookup users) {
		this.store = store;
		this.users = users;
	}

	/** One round. Never throws. */
	Result runOnce() {
		try {
			if (!store.available()) {
				return new Result(0, 0, 0, 0, false);
			}
			List<String> uids = store.allUids();
			List<String> gone = new ArrayList<>();
			int unknown = 0;
			for (String uid : uids) {
				Existence e;
				try {
					e = users.check(uid);
				} catch (RuntimeException ex) {
					e = Existence.UNKNOWN;
				}
				if (e == Existence.GONE) gone.add(uid);
				else if (e == Existence.UNKNOWN) unknown++;
			}
			if (gone.size() > 3 && gone.size() * 2 > uids.size()) {
				log.error("Passkey clean-up: UAS says {} of {} passkey users are gone - looks like a broken lookup, deleting nothing", gone.size(), uids.size());
				return new Result(uids.size(), gone.size(), unknown, 0, true);
			}
			int removed = 0;
			for (String uid : gone) {
				int n = store.removeUser(uid);
				removed++;
				log.info("Passkey clean-up: user uid {} no longer exists, removed {} passkey(s)", uid, n);
			}
			if (removed > 0 || unknown > 0) {
				log.info("Passkey clean-up: checked {}, removed {} deleted user(s), {} could not be checked (kept)", uids.size(), removed, unknown);
			}
			return new Result(uids.size(), gone.size(), unknown, removed, false);
		} catch (Exception e) {
			log.warn("Passkey clean-up round failed, will try again: {}", e.toString());
			return new Result(0, 0, 0, 0, false);
		}
	}

	/** Starts the periodic clean-up on a daemon thread; first round after 10 minutes. */
	void start(long intervalMinutes) {
		if (intervalMinutes <= 0) {
			log.info("Passkey clean-up is off (passkey.cleanup.interval_minutes=0)");
			return;
		}
		ScheduledExecutorService ex = Executors.newSingleThreadScheduledExecutor(r -> {
			Thread t = new Thread(r, "passkey-cleanup");
			t.setDaemon(true);
			return t;
		});
		ex.scheduleWithFixedDelay(this::runOnce, Math.min(10, intervalMinutes), intervalMinutes, TimeUnit.MINUTES);
		log.info("Passkey clean-up every {} minutes", intervalMinutes);
	}
}
