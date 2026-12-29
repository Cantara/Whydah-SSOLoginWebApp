package net.whydah.sso.dao;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.List;

import org.junit.Test;

import net.whydah.sso.application.types.Application;

public class AppNamesTest {

    private static Application app(String id, String name, String url) {
        Application a = new Application(id, name);
        a.setApplicationUrl(url);
        return a;
    }

    private final List<Application> apps = List.of(
            app("2210", "Whydah-SSOLoginWebApp", "https://whydahdev.cantara.no/sso/"),
            app("2250", "PQC-Showcase", "https://whydahdev.cantara.no/pqc/"),
            app("2251", "Whydah-AppAdminWebApp", "https://whydahdev.cantara.no/appadmin"),
            app("9001", "Root app", "https://other.example.com"));

    @Test
    public void picksTheAppWhoseAddressMatchesLongest() {
        assertEquals("PQC-Showcase", AppNames.nameFor(apps, "https://whydahdev.cantara.no/pqc/callback?x=1"));
        assertEquals("Whydah-AppAdminWebApp", AppNames.nameFor(apps, "https://whydahdev.cantara.no/appadmin/"));
        assertEquals("Root app", AppNames.nameFor(apps, "https://www.other.example.com/deep/page"));
    }

    @Test
    public void onlyWholePathSegmentsMatch() {
        assertNull(AppNames.nameFor(apps, "https://whydahdev.cantara.no/pqcfake/"));
    }

    @Test
    public void noNameForOAuth2OrUnknownOrRelative() {
        assertNull(AppNames.nameFor(apps, "https://whydahdev.cantara.no/oauth2/user?oauth_session=abc"));
        assertNull(AppNames.nameFor(apps, "https://unknown.example.org/"));
        assertNull(AppNames.nameFor(apps, "welcome"));
        assertNull(AppNames.nameFor(apps, null));
        assertNull(AppNames.nameFor(null, "https://whydahdev.cantara.no/pqc/"));
    }

    @Test
    public void portsMustMatch() {
        assertNull(AppNames.nameFor(apps, "https://whydahdev.cantara.no:8443/pqc/"));
    }
}
