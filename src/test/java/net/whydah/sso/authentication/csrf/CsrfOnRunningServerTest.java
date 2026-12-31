package net.whydah.sso.authentication.csrf;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import net.whydah.sso.ServerRunner;
import net.whydah.sso.config.ApplicationMode;

/**
 * The real server, two browsers. Before this change a token from browser A was accepted from browser B,
 * because tokens were only looked up in a shared map.
 */
public class CsrfOnRunningServerTest {

	private static ServerRunner server;
	private static String base;
	private static final HttpClient HTTP = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
			.connectTimeout(Duration.ofSeconds(5)).build();
	private static final Pattern TOKEN = Pattern.compile("name=\"CSRFtoken\"[^>]*value=\"([^\"]+)\"");

	@BeforeClass
	public static void start() throws Exception {
		System.setProperty(ApplicationMode.IAM_MODE_KEY, ApplicationMode.DEV);
		server = new ServerRunner(0);
		server.start();
		base = "http://localhost:" + server.getLocalPort() + "/sso";
	}

	@AfterClass
	public static void stop() throws Exception {
		if (server != null) {
			server.stop();
		}
	}

	/** A browser: its CSRF cookie, and the token from a page it was shown. */
	private record Browser(String cookie, String token) {}

	/** The reset-password form: it carries a token and needs no backend (the sign-in page needs STS first). */
	private static Browser openSignInPage() throws Exception {
		HttpResponse<String> r = HTTP.send(HttpRequest.newBuilder(URI.create(base + "/resetpassword")).timeout(Duration.ofSeconds(60)).GET().build(),
				HttpResponse.BodyHandlers.ofString());
		String cookie = r.headers().allValues("Set-Cookie").stream().filter(h -> h.startsWith(CsrfFilter.COOKIE_PLAIN + "="))
				.map(h -> h.substring(0, h.indexOf(';'))).findFirst().orElse(null);
		Matcher m = TOKEN.matcher(r.body());
		assertTrue("reset-password page should carry a CSRF token (HTTP " + r.statusCode() + ")", m.find());
		assertNotNull("reset-password page should set the CSRF cookie", cookie);
		return new Browser(cookie, m.group(1));
	}

	private static HttpResponse<String> post(String path, String cookie, String form) throws Exception {
		HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(60))
				.header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(form));
		if (cookie != null) {
			b.header("Cookie", cookie);
		}
		return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
	}

	private static String enc(String s) {
		return URLEncoder.encode(s, StandardCharsets.UTF_8);
	}

	/** NewUserController sends a refused sign-up back to the sign-in page (login.ftl posts to /sso/action). */
	private static boolean backOnSignInPage(HttpResponse<String> r) {
		return r.body().contains("action=\"/sso/action\"");
	}

	private static final String SIGNUP = "username=alice2026&useremail=alice%40example.test&firstname=Alice&lastname=Tester&cellphone=12345678";

	@Test
	public void signupRefusesATokenFromAnotherBrowser() throws Exception {
		Browser a = openSignInPage();
		Browser b = openSignInPage();
		assertNotEquals(a.cookie(), b.cookie());
		HttpResponse<String> r = post("/signup", b.cookie(), SIGNUP + "&CSRFtoken=" + enc(a.token()));
		assertTrue("browser B used browser A's token and was not refused: HTTP " + r.statusCode() + " "
				+ r.body().replaceAll("\\s+", " ").substring(0, Math.min(600, r.body().length())), backOnSignInPage(r));
	}

	@Test
	public void signupWithItsOwnTokenGetsPastTheCsrfCheck() throws Exception {
		Browser a = openSignInPage();
		assertFalse("own token was refused", backOnSignInPage(post("/signup", a.cookie(), SIGNUP + "&CSRFtoken=" + enc(a.token()))));
	}

	@Test
	public void resetLinkNeedsThisBrowsersToken() throws Exception {
		Browser a = openSignInPage();
		Browser b = openSignInPage();
		assertEquals(403, post("/resetpassword", b.cookie(), "username=alice2026&CSRFtoken=" + enc(a.token())).statusCode());
		assertEquals(403, post("/resetpassword", a.cookie(), "username=alice2026").statusCode());
		assertNotEquals(403, post("/resetpassword", a.cookie(), "username=alice2026&CSRFtoken=" + enc(a.token())).statusCode());
	}

	/** Spring decodes the path and drops ";x" before routing, so the filter must see the same path. */
	@Test
	public void differentlyWrittenPathsAreCheckedToo() throws Exception {
		for (String p : new String[] {"/resetpasswor%64", "/resetpassword;x=1", "/aad_basicinfo_confirm;x=1",
				"/aad%5Fbasicinfo_confirm", "/google/basicinfo%5Fconfirm", "/microsoft/credential_confirm;x", "/%76ipps/credential_confirm"}) {
			assertEquals(p, 403, post(p, null, "username=alice2026").statusCode());
		}
	}

	@Test
	public void confirmPageRefusesTokenFromAnotherBrowserAndAcceptsItsOwn() throws Exception {
		Browser a = openSignInPage();
		Browser b = openSignInPage();
		assertEquals(403, post("/vipps/basicinfo_confirm", b.cookie(), "CSRFtoken=" + enc(a.token())).statusCode());
		assertEquals(403, post("/vipps/basicinfo_confirm", a.cookie(), "").statusCode());
		assertNotEquals(403, post("/vipps/basicinfo_confirm", a.cookie(), "CSRFtoken=" + enc(a.token())).statusCode());
	}
}
