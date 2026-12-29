package net.whydah.sso.errorhandling;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import net.whydah.sso.ServerRunner;
import net.whydah.sso.config.ApplicationMode;

/** A mistyped address or a broken reset link must give a person a page, never server internals. */
public class FriendlyErrorPagesTest {

    private static ServerRunner server;
    private static String base;
    private static final HttpClient http = HttpClient.newHttpClient();

    @BeforeClass
    public static void start() throws Exception {
        System.setProperty(ApplicationMode.IAM_MODE_KEY, ApplicationMode.DEV);
        server = new ServerRunner(0);
        server.start();
        base = "http://localhost:" + server.getLocalPort() + "/sso/";
    }

    @AfterClass
    public static void stop() throws Exception {
        if (server != null) server.stop();
    }

    private static HttpResponse<String> get(String path, String accept) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(base + path)).header("Accept", accept).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static void assertNoInternals(HttpResponse<String> r) {
        String b = r.body();
        for (String leak : new String[] { "Jetty", "jakarta.servlet", "Exception", "localhost:", "RequestDispatcher", "out of bounds" }) {
            assertFalse("page leaks '" + leak + "': " + b, b.contains(leak));
        }
        assertNull("Server header leaks the version", r.headers().firstValue("Server").orElse(null));
    }

    @Test
    public void aMistypedAddressShowsANotFoundPage() throws Exception {
        HttpResponse<String> r = get("nosuchpage", "text/html,application/xhtml+xml,*/*;q=0.8");
        assertEquals(404, r.statusCode());
        assertTrue(r.body(), r.body().contains("Page not found"));
        assertNoInternals(r);
    }

    @Test
    public void aMistypedAddressStillAnswersJsonToPrograms() throws Exception {
        HttpResponse<String> r = get("nosuchpage", "application/json");
        assertEquals(404, r.statusCode());
        assertFalse(r.body().contains("Page not found"));
    }

    @Test
    public void staticFilesStillLoad() throws Exception {
        assertEquals(200, get("css/whydah.css", "text/css").statusCode());
        assertEquals(404, get("css/nosuch.css", "text/html").statusCode());
    }

    @Test
    public void aBrokenResetLinkShowsTheExpiredPage() throws Exception {
        HttpResponse<String> r = get("changepassword/notarealtoken", "text/html");
        assertEquals(200, r.statusCode());
        assertTrue(r.body(), r.body().contains("This link has expired"));
        assertTrue(r.body().contains("/sso/resetpassword"));
        assertNoInternals(r);
    }
}
