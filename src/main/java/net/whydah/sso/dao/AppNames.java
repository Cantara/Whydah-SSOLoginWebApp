package net.whydah.sso.dao;

import java.net.URI;
import java.util.List;
import java.util.Locale;

import net.whydah.sso.application.types.Application;

/**
 * Finds which app a sign-in is for, from the address the person returns to, so the page can say
 * "Sign in to continue to <app>". Only a display hint: it never decides where anyone is sent.
 */
public final class AppNames {

    private AppNames() {
    }

    /**
     * The name of the app whose address is the longest match for redirectURI (same host and port, and the
     * app's path is a whole-segment prefix of the return path), or null when there is none or the return
     * goes to OAuth2 (whose own address says nothing about the app).
     */
    public static String nameFor(List<Application> apps, String redirectURI) {
        if (apps == null || redirectURI == null || redirectURI.isBlank()) return null;
        if (redirectURI.contains("oauth2/user?oauth_session=")) return null;
        String[] target = split(redirectURI);
        if (target == null) return null;
        String best = null;
        int bestLen = -1;
        for (Application app : apps) {
            if (app == null || app.getName() == null || app.getName().isBlank()) continue;
            String[] a = split(app.getApplicationUrl());
            if (a == null || !a[0].equals(target[0])) continue;
            boolean prefix = target[1].equals(a[1]) || a[1].isEmpty() || target[1].startsWith(a[1] + "/");
            if (prefix && a[1].length() > bestLen) {
                best = app.getName();
                bestLen = a[1].length();
            }
        }
        return best;
    }

    /** [host:port, path without trailing slash], lower-cased; null when it is not an absolute http(s) address. */
    static String[] split(String url) {
        if (url == null) return null;
        try {
            URI u = new URI(url.trim());
            String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
            if (!scheme.equals("http") && !scheme.equals("https") || u.getHost() == null) return null;
            int port = u.getPort() != -1 ? u.getPort() : (scheme.equals("https") ? 443 : 80);
            String host = u.getHost().toLowerCase(Locale.ROOT).replaceFirst("^www\\.", "");
            String path = u.getPath() == null ? "" : u.getPath().toLowerCase(Locale.ROOT).replaceAll("/+$", "");
            return new String[] { host + ":" + port, path };
        } catch (Exception e) {
            return null;
        }
    }
}
