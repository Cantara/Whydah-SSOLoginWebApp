package net.whydah.sso.authentication.csrf;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import jakarta.servlet.FilterChain;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/** Drives CsrfFilter with stand-in requests: one browser per cookie jar. */
public class CsrfFilterTest {

	private final CsrfTokensTest.MovableClock clock = new CsrfTokensTest.MovableClock();
	private final CsrfFilter filter = new CsrfFilter(true);

	@Before
	public void keys() {
		Csrf.use(new CsrfTokens(CsrfTokensTest.KEY, Duration.ofMinutes(30), clock));
	}

	@After
	public void reset() {
		Csrf.use(null);
	}

	/** What one request produced. */
	static final class Result {
		int status = 200;
		boolean reachedController;
		String issuedToken;
		final List<String> setCookies = new ArrayList<>();
		final StringWriter body = new StringWriter();
	}

	private Result send(String method, String path, String cookie, Map<String, String> params) throws Exception {
		Result r = new Result();
		HttpServletRequest req = (HttpServletRequest) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] {HttpServletRequest.class}, (p, m, a) -> switch (m.getName()) {
					case "getMethod" -> method;
					case "getServletPath" -> "";
					case "getPathInfo" -> path;
					case "getRequestURI" -> "/sso" + path;
					case "getContextPath" -> "/sso";
					case "getParameter" -> params.get((String) a[0]);
					case "getCookies" -> cookie == null ? null : new Cookie[] {new Cookie("other", "x"), new Cookie(CsrfFilter.COOKIE_SECURE, cookie)};
					default -> null;
				});
		PrintWriter out = new PrintWriter(r.body);
		HttpServletResponse res = (HttpServletResponse) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] {HttpServletResponse.class}, (p, m, a) -> {
					switch (m.getName()) {
					case "addHeader" -> { if ("Set-Cookie".equals(a[0])) r.setCookies.add((String) a[1]); }
					case "setStatus" -> r.status = (Integer) a[0];
					case "getWriter" -> { return out; }
					default -> { }
					}
					return null;
				});
		FilterChain controller = (q, s) -> {
			r.reachedController = true;
			r.issuedToken = Csrf.issue(); // what a page rendered in this request would put in its form
		};
		filter.doFilter(req, res, controller);
		out.flush();
		return r;
	}

	private static Map<String, String> params(String... kv) {
		Map<String, String> m = new HashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			m.put(kv[i], kv[i + 1]);
		}
		return m;
	}

	private static String cookieValue(Result r) {
		String h = r.setCookies.get(0);
		return h.substring(h.indexOf('=') + 1, h.indexOf(';'));
	}

	@Test
	public void firstVisitGetsAHardenedBindingCookie() throws Exception {
		Result r = send("GET", "/login", null, params());
		assertEquals(1, r.setCookies.size());
		String h = r.setCookies.get(0);
		assertTrue(h, h.startsWith("__Host-whydah_csrf="));
		assertTrue(h, h.contains("; Path=/; HttpOnly; SameSite=Lax; Secure"));
		assertFalse("no Domain, so a subdomain cannot plant it", h.contains("Domain"));
		assertTrue(CsrfTokens.isWellFormedBinding(cookieValue(r)));
	}

	@Test
	public void plainHttpSiteGetsAPlainCookie() throws Exception {
		CsrfFilter http = new CsrfFilter(false);
		assertEquals("whydah_csrf=abc; Path=/; HttpOnly; SameSite=Lax", http.cookieHeader("abc"));
	}

	@Test
	public void browserWithACookieKeepsIt() throws Exception {
		Result first = send("GET", "/login", null, params());
		Result second = send("GET", "/login", cookieValue(first), params());
		assertTrue(second.setCookies.isEmpty());
	}

	@Test
	public void normalFlowPageThenConfirmPasses() throws Exception {
		Result page = send("GET", "/vipps/login", null, params());
		String browser = cookieValue(page);
		Result post = send("POST", "/vipps/basicinfo_confirm", browser, params("CSRFtoken", page.issuedToken));
		assertTrue(post.reachedController);
		assertEquals(200, post.status);
	}

	@Test
	public void tokenFromBrowserAIsRefusedForBrowserB() throws Exception {
		Result a = send("GET", "/login", null, params());
		Result b = send("GET", "/login", null, params());
		Result post = send("POST", "/vipps/basicinfo_confirm", cookieValue(b), params("CSRFtoken", a.issuedToken));
		assertFalse(post.reachedController);
		assertEquals(403, post.status);
		assertTrue(post.body.toString().contains("This page has expired"));
	}

	@Test
	public void missingTokenOrMissingCookieIsRefused() throws Exception {
		Result page = send("GET", "/login", null, params());
		assertEquals(403, send("POST", "/aad_credential_confirm", cookieValue(page), params()).status);
		Result noCookie = send("POST", "/aad_credential_confirm", null, params("CSRFtoken", page.issuedToken));
		assertEquals("a fresh cookie is not the one the token was issued to", 403, noCookie.status);
	}

	@Test
	public void expiredTokenIsRefused() throws Exception {
		Result page = send("GET", "/login", null, params());
		clock.millis += Duration.ofMinutes(31).toMillis();
		Result post = send("POST", "/google/credential_confirm", cookieValue(page), params("CSRFtoken", page.issuedToken));
		assertEquals(403, post.status);
	}

	@Test
	public void checkedForEveryMethodOnConfirmPages() throws Exception {
		for (String p : new String[] {"/vipps/basicinfo_confirm", "/microsoft/credential_confirm", "/whydah_basicinfo_confirm",
				"/google_credential_confirm", "/aad_basicinfo_confirm", "/rebel/basicinfo_confirm/"}) {
			assertEquals(p, 403, send("GET", p, null, params()).status);
		}
	}

	@Test
	public void resetPasswordChecksOnlyWhenSendingALink() throws Exception {
		assertTrue("showing the form needs no token", send("GET", "/resetpassword", null, params()).reachedController);
		Result page = send("GET", "/resetpassword", null, params());
		assertEquals(403, send("POST", "/resetpassword", cookieValue(page), params("username", "alice")).status);
		Result ok = send("POST", "/resetpassword", cookieValue(page), params("username", "alice", "CSRFtoken", page.issuedToken));
		assertTrue(ok.reachedController);
	}

	@Test
	public void otherPathsAreLeftToTheirControllers() throws Exception {
		for (String p : new String[] {"/action", "/login", "/signup", "/crmdata", "/passkey/login/start", "/logoutaction", "/health"}) {
			assertTrue(p, send("POST", p, null, params()).reachedController);
		}
	}

	@Test
	public void bindingDoesNotLeakOutOfTheRequest() throws Exception {
		Result page = send("GET", "/login", null, params());
		assertTrue(page.issuedToken.contains("."));
		assertEquals("", Csrf.issue());
		assertFalse(Csrf.isValid(page.issuedToken));
	}

	@Test
	public void sessionDaoStyleCheckInsideARequestUsesThisBrowser() throws Exception {
		Result a = send("GET", "/login", null, params());
		AtomicReference<Boolean> seen = new AtomicReference<>();
		// the controllers that check themselves (sign-in, new user, password change, CRM, passkeys) call Csrf.isValid
		HttpServletRequest req = (HttpServletRequest) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] {HttpServletRequest.class}, (p, m, args) -> switch (m.getName()) {
					case "getServletPath" -> "";
					case "getPathInfo" -> "/action";
					case "getRequestURI" -> "/sso/action";
					case "getContextPath" -> "/sso";
					case "getCookies" -> new Cookie[] {new Cookie(CsrfFilter.COOKIE_SECURE, cookieValue(a))};
					default -> null;
				});
		HttpServletResponse res = (HttpServletResponse) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] {HttpServletResponse.class}, (p, m, args) -> null);
		filter.doFilter(req, res, (q, s) -> seen.set(Csrf.isValid(a.issuedToken)));
		assertTrue(seen.get());
		Result b = send("GET", "/login", null, params());
		filter.doFilter(req, res, (q, s) -> seen.set(Csrf.isValid(b.issuedToken)));
		assertFalse("token from another browser", seen.get());
	}
}
