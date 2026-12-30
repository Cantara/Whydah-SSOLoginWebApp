package net.whydah.sso.useradmin;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.atomic.AtomicLong;

import org.junit.Test;

public class ResetLimiterTest {

    @Test
    public void capsMailsPerUsernameAndFreesUpAfterTheWindow() {
        AtomicLong now = new AtomicLong(1_000_000L);
        PasswordChangeController.ResetLimiter limiter = new PasswordChangeController.ResetLimiter(now::get);
        for (int i = 0; i < PasswordChangeController.ResetLimiter.MAX_PER_WINDOW; i++) {
            assertTrue(limiter.tryAcquire("anna"));
        }
        assertFalse(limiter.tryAcquire("anna"));
        assertFalse("case must not get around the cap", limiter.tryAcquire("ANNA"));
        assertTrue("other usernames are not affected", limiter.tryAcquire("bob"));
        now.addAndGet(PasswordChangeController.ResetLimiter.WINDOW_MINUTES * 60_000L + 1);
        assertTrue(limiter.tryAcquire("anna"));
    }
}
