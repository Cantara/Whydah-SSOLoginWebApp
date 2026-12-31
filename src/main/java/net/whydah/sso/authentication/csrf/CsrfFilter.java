package net.whydah.sso.authentication.csrf;

import java.io.IOException;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Binds CSRF tokens to the browser, and checks them where no controller did.
 *
 * <ul>
 * <li>Every browser gets a random binding value in a cookie: HttpOnly, SameSite=Lax, and over https
 * {@code __Host-}-prefixed and Secure, so neither page scripts nor a sibling subdomain can read or plant it.
 * While a request runs the value is available to {@link Csrf}, which every existing
 * {@code SessionDao.getCSRFtoken()} / {@code validCSRFToken(..)} call goes through.</li>
 * <li>The sign-in, new user, password change, CRM and passkey handlers already check the token themselves.
 * This filter adds the check, for every HTTP method, to the provider confirm pages ({@code .../basicinfo_confirm},
 * {@code .../credential_confirm}, which create or link accounts) and to sending a reset link
 * ({@code /resetpassword} with a username).</li>
 * </ul>
 */
public class CsrfFilter implements Filter {

	private static final Logger log = LoggerFactory.getLogger(CsrfFilter.class);
	public static final String COOKIE_SECURE = "__Host-whydah_csrf";
	public static final String COOKIE_PLAIN = "whydah_csrf";
	public static final String PARAM = "CSRFtoken";

	private static final Pattern CONFIRM = Pattern.compile(
			"^/(?:[A-Za-z0-9]+/(?:basicinfo|credential)_confirm|(?:aad|google|whydah)_(?:basicinfo|credential)_confirm)/?$");

	private final boolean secure;

	/** @param secure true when the site is served over https (myuri starts with https): the cookie gets Secure and the __Host- prefix */
	public CsrfFilter(boolean secure) {
		this.secure = secure;
	}

	@Override
	public void doFilter(ServletRequest req, ServletResponse res, FilterChain chain) throws IOException, ServletException {
		if (!(req instanceof HttpServletRequest request) || !(res instanceof HttpServletResponse response)) {
			chain.doFilter(req, res);
			return;
		}
		String binding = readBinding(request);
		if (binding == null) {
			binding = CsrfTokens.newBinding();
			response.addHeader("Set-Cookie", cookieHeader(binding));
		}
		Csrf.bind(binding);
		try {
			if (needsCheck(request) && !Csrf.isValid(request.getParameter(PARAM))) {
				log.warn("CSRF token missing, expired or from another browser on {} {}, refused",
						request.getMethod(), path(request));
				refuse(response);
				return;
			}
			chain.doFilter(request, response);
		} finally {
			Csrf.unbind();
		}
	}

	String cookieName() {
		return secure ? COOKIE_SECURE : COOKIE_PLAIN;
	}

	String cookieHeader(String binding) {
		return cookieName() + "=" + binding + "; Path=/; HttpOnly; SameSite=Lax" + (secure ? "; Secure" : "");
	}

	private String readBinding(HttpServletRequest request) {
		Cookie[] cookies = request.getCookies();
		if (cookies == null) {
			return null;
		}
		for (Cookie c : cookies) {
			if (cookieName().equals(c.getName()) && CsrfTokens.isWellFormedBinding(c.getValue())) {
				return c.getValue();
			}
		}
		return null;
	}

	/**
	 * The path as the servlet container decoded and normalized it, which is what Spring routes on. The raw
	 * request URI would let an encoded letter or a ";x" path parameter slip past the check.
	 */
	static String path(HttpServletRequest request) {
		String servletPath = request.getServletPath() == null ? "" : request.getServletPath();
		String pathInfo = request.getPathInfo() == null ? "" : request.getPathInfo();
		return servletPath + pathInfo;
	}

	static boolean needsCheck(HttpServletRequest request) {
		String p = path(request);
		if (CONFIRM.matcher(p).matches()) {
			return true;
		}
		return (p.equals("/resetpassword") || p.equals("/resetpassword/")) && request.getParameter("username") != null;
	}

	private static void refuse(HttpServletResponse response) throws IOException {
		response.setStatus(HttpServletResponse.SC_FORBIDDEN);
		response.setContentType("text/html;charset=UTF-8");
		response.setHeader("Cache-Control", "no-store");
		response.getWriter().write("<!DOCTYPE html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" "
				+ "content=\"width=device-width, initial-scale=1\"><title>Page expired</title></head><body>"
				+ "<p>This page has expired. Go back, reload the page and try again.</p>"
				+ "<p><a href=\"/sso/login\">Sign in</a></p></body></html>");
	}
}
