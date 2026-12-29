package net.whydah.sso.useradmin;

import com.sun.jersey.core.util.Base64;

public class PasswordChangeToken {
    private final String user;
    private final long timeout;
    private final String token;

    public PasswordChangeToken(String token) {
        this.token = token;
        // A link that was cut short, mistyped or made up must read as "not valid", not crash the page.
        String u = "";
        long t = 0;
        try {
            String decoded = token == null || token.isEmpty() ? "" : Base64.base64Decode(token);
            String[] elements = decoded.split(":");
            if (elements.length >= 2 && !elements[0].isEmpty()) {
                t = Long.parseLong(elements[1].trim());
                u = elements[0];
            }
        } catch (RuntimeException e) {
            u = "";
            t = 0;
        }
        user = u;
        timeout = t;
    }

    public boolean isValid() {
        return !user.isEmpty() && timeout > System.currentTimeMillis();
    }

    public String getUser() {
        return user;
    }

    public String getToken() {
        return token;
    }

    @Override
    public String toString() {
        return "PasswordChangeToken{" +
                "user='" + user + '\'' +
                ", timeout=" + timeout +
                '}';
    }
}
