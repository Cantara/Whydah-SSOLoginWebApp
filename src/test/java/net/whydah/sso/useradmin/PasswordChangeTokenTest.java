package net.whydah.sso.useradmin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import org.junit.Test;

public class PasswordChangeTokenTest {

    private static String b64(String s) {
        return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void aBrokenLinkIsNotValidAndDoesNotThrow() {
        for (String t : new String[] { null, "", "notarealtoken", b64("justauser"), b64("user:notanumber"), b64(":123"), "%%%" }) {
            PasswordChangeToken p = new PasswordChangeToken(t);
            assertFalse("should not be valid: " + t, p.isValid());
            assertEquals("", p.getUser());
        }
    }

    @Test
    public void aFreshLinkIsValid() {
        PasswordChangeToken p = new PasswordChangeToken(b64("anna:" + (System.currentTimeMillis() + 600_000)));
        assertTrue(p.isValid());
        assertEquals("anna", p.getUser());
    }

    @Test
    public void anOldLinkIsNotValidButKeepsTheUser() {
        PasswordChangeToken p = new PasswordChangeToken(b64("anna:" + (System.currentTimeMillis() - 1)));
        assertFalse(p.isValid());
        assertEquals("anna", p.getUser());
    }
}
