package net.whydah.sso.authentication.passkey;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import net.whydah.sso.dao.SessionDao;
import net.whydah.sso.user.helpers.UserTokenXpathHelper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ui.Model;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * "Sign in faster next time": right after a password sign-in, a person with no passkey sees a one-time offer
 * on the action page before being sent on (ported from the 1881 SSO). "Not now" sets a cookie, from the page,
 * that hides it on that device for 30 days. The page also skips it when the device cannot make a passkey.
 *
 * Continuing goes through /sso/login with the original redirectURI, so the app gets a FRESH one-time ticket
 * however long the person took. Any problem here means no offer: it can never block a sign-in.
 */
public final class PasskeyOffer {
	private static final Logger log = LoggerFactory.getLogger(PasskeyOffer.class);
	public static final String LATER_COOKIE = "whydah_passkey_later";

	private PasskeyOffer() {}

	/**
	 * Called by the password sign-in just before the action page is rendered. Adds passkeyOffer (and what the
	 * page needs for it) to the model when the person should be asked; otherwise leaves the model untouched.
	 */
	public static void addIfEligible(HttpServletRequest request, Model model, String userTokenXml, String originalRedirectURI) {
		try {
			if (request == null || !Passkeys.enabled()) {
				return;
			}
			String uid = UserTokenXpathHelper.getUserID(userTokenXml);
			String username = UserTokenXpathHelper.getUserName(userTokenXml);
			if (shouldOffer(Passkeys.get(), uid, username, laterChosen(request))) {
				String first = UserTokenXpathHelper.getFirstName(userTokenXml);
				model.addAttribute("passkeyOffer", true);
				model.addAttribute("passkeyFirstName", first == null ? "" : first.trim());
				model.addAttribute("passkeyContinue", continueUrl(originalRedirectURI));
				SessionDao.instance.addModel_CSRFtoken(model);
			}
		} catch (Exception e) {
			log.warn("Passkey offer skipped: {}", e.toString());
		}
	}

	/** Where "Continue" goes: the normal signed-in hand-over, which makes a fresh ticket for the app. */
	static String continueUrl(String originalRedirectURI) {
		String r = originalRedirectURI == null || originalRedirectURI.isBlank() ? "welcome" : originalRedirectURI;
		return "/sso/login?redirectURI=" + URLEncoder.encode(r, StandardCharsets.UTF_8);
	}

	/** The decision, apart from the servlet plumbing. Never throws. */
	static boolean shouldOffer(Passkeys p, String uid, String username, boolean laterChosen) {
		try {
			if (laterChosen || uid == null || uid.isBlank() || username == null || username.isBlank()) {
				return false;
			}
			return p.mayUse(uid, username) && p.store.count(uid) == 0;
		} catch (Exception e) {
			log.warn("Passkey offer check failed for uid {}: {}", uid, e.toString());
			return false;
		}
	}

	private static boolean laterChosen(HttpServletRequest request) {
		Cookie[] cookies = request.getCookies();
		if (cookies != null) {
			for (Cookie c : cookies) {
				if (LATER_COOKIE.equals(c.getName())) return true;
			}
		}
		return false;
	}
}
