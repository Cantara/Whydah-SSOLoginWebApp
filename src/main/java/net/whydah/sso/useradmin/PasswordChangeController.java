package net.whydah.sso.useradmin;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.UUID;

import javax.ws.rs.core.MediaType;
import javax.ws.rs.core.UriBuilder;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.RequestMapping;

import com.sun.jersey.api.client.Client;
import com.sun.jersey.api.client.ClientResponse;
import com.sun.jersey.api.client.WebResource;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import net.whydah.sso.authentication.CookieManager;
import net.whydah.sso.authentication.UserNameAndPasswordCredential;
import net.whydah.sso.authentication.whydah.clients.WhydahServiceClient;
import net.whydah.sso.config.AppConfig;
import net.whydah.sso.dao.ConstantValue;
import net.whydah.sso.dao.SessionDao;
import net.whydah.sso.ddd.model.user.Password;
import net.whydah.sso.ddd.model.user.UserName;
import net.whydah.sso.user.helpers.UserTokenXpathHelper;
import net.whydah.sso.user.types.UserCredential;

/**
 * Password management self service.
 */
@Controller
public class PasswordChangeController {
	private static final Logger log = LoggerFactory.getLogger(PasswordChangeController.class);
	private static final Client uasClient = Client.create();
	private URI uasServiceUri;


	public PasswordChangeController() throws IOException {
		uasServiceUri = UriBuilder.fromUri(AppConfig.readProperties().getProperty("useradminservice")).build();
	}

	@RequestMapping("/test/*")
	public String t1(HttpServletRequest request) {
		String path = request.getPathInfo();
		return path.substring(path.lastIndexOf('/') + 1);
	}

	@RequestMapping("/resetpassword")
	public String resetpassword(HttpServletRequest request, HttpServletResponse response, Model model) {
		log.trace("resetpassword was called");
		SessionDao.instance.addModel_LOGO_URL(model);
		SessionDao.instance.addModel_MYURI(model);
		SessionDao.instance.addModel_CSRFtoken(model);
		SessionDao.instance.setCSP(response);

		String redirectURI = SessionDao.instance.getFromRequest_RedirectURI(request);
		model.addAttribute(ConstantValue.REDIRECT_URI, redirectURI);

		if (request.getParameter("username") == null || request.getParameter("username").length() < 3) {
			return "resetpassword";
		}
		if (!UserName.isValid(request.getParameter("username"))) {
			model.addAttribute("error", "\nIllegal username");
			return "resetpassword";
		}
		
		String username = new UserName(request.getParameter("username")).getInput();
		model.addAttribute("username", username);

		// Same answer whether or not the account exists, so the page cannot be used to find
		// out who has an account. The lookup and the mail run in the background, so the answer
		// also takes the same time either way. Misses and failures go to the log only.
		if (RESET_LIMITER.tryAcquire(username)) {
			RESET_SENDER.execute(() -> sendResetLink(username, redirectURI));
		} else {
			log.warn("resetpassword - too many requests for one username in {} minutes, not sending another link", ResetLimiter.WINDOW_MINUTES);
		}
		return "resetpassworddone";
	}

	static final ResetLimiter RESET_LIMITER = new ResetLimiter();
	private static final java.util.concurrent.ExecutorService RESET_SENDER = java.util.concurrent.Executors.newFixedThreadPool(2, r -> {
		Thread t = new Thread(r, "resetpassword-sender");
		t.setDaemon(true);
		return t;
	});

	private void sendResetLink(String username, String redirectURI) {
		try {
			if (!SessionDao.instance.checkIfUserExists(username)) {
				log.info("resetpassword - no such user, no link sent");
				return;
			}
			WebResource uasWR = uasClient.resource(uasServiceUri).path(SessionDao.instance.getServiceClient().getMyAppTokenID() + "/auth/password/reset/username/" + username);
			ClientResponse uasResponse = uasWR.type(MediaType.APPLICATION_JSON).post(ClientResponse.class);
			if (uasResponse.getStatus() != ClientResponse.Status.OK.getStatusCode()) {
				log.error("resetpassword - UAS answered {} for a reset request: {}", uasResponse.getStatus(), uasResponse.getEntity(String.class));
				return;
			}
			if (redirectURI != null && redirectURI.length() > 10) {
				SessionDao.instance.addRedirectURIForNewUser(username, redirectURI);
			}
		} catch (Exception e) {
			log.error("resetpassword - could not send the reset link", e);
		}
	}

	/** At most MAX_PER_WINDOW reset mails per username per window, so nobody can flood an inbox. */
	static final class ResetLimiter {
		static final int MAX_PER_WINDOW = 3;
		static final long WINDOW_MINUTES = 15;
		private final java.util.concurrent.ConcurrentHashMap<String, java.util.Deque<Long>> sent = new java.util.concurrent.ConcurrentHashMap<>();
		private final java.util.function.LongSupplier clock;

		ResetLimiter() { this(System::currentTimeMillis); }
		ResetLimiter(java.util.function.LongSupplier clock) { this.clock = clock; }

		boolean tryAcquire(String username) {
			long now = clock.getAsLong();
			long cutoff = now - WINDOW_MINUTES * 60_000L;
			if (sent.size() > 10_000) {
				sent.entrySet().removeIf(e -> { synchronized (e.getValue()) { return e.getValue().isEmpty() || e.getValue().peekLast() < cutoff; } });
			}
			java.util.Deque<Long> times = sent.computeIfAbsent(username.toLowerCase(java.util.Locale.ROOT), k -> new java.util.ArrayDeque<>());
			synchronized (times) {
				while (!times.isEmpty() && times.peekFirst() < cutoff) times.pollFirst();
				if (times.size() >= MAX_PER_WINDOW) return false;
				times.addLast(now);
				return true;
			}
		}
	}

	@RequestMapping("/changepassword/*")
	public String changePasswordFromLink(HttpServletRequest request, HttpServletResponse response, Model model) {
		log.warn("changePasswordFromLink was called");
		PasswordChangeToken passwordChangeToken = getTokenFromPath(request);
		//model.addAttribute(SessionHelper.LOGO_URL, LOGOURL);
		SessionDao.instance.addModel_LOGO_URL(model);
		//model.addAttribute(ConstantValue.MYURI, properties.getProperty("myuri"));
		SessionDao.instance.addModel_MYURI(model);
		SessionDao.instance.addModel_CSRFtoken(model);
		SessionDao.instance.setCSP(response);

		String redirectURI = passwordChangeToken.getUser().isEmpty() ? null : SessionDao.instance.getRedirectURIForNewUser(passwordChangeToken.getUser());
		if(redirectURI!=null) {
			model.addAttribute(ConstantValue.REDIRECT_URI, redirectURI);
		}

		model.addAttribute("username", passwordChangeToken.getUser());
		model.addAttribute("token", passwordChangeToken.getToken());
		if (!passwordChangeToken.isValid()) {
			return "changepasswordtokentimedout";
		} else {
			return "changepassword";
		}
	}

	@RequestMapping("/dochangepassword/*")
	public String doChangePasswordFromLink(HttpServletRequest request, HttpServletResponse response, Model model) {
		log.trace("doChangePasswordFromLink was called");
		SessionDao.instance.addModel_LOGO_URL(model);

		String redirectURI =  SessionDao.instance.getFromRequest_RedirectURI(request);
		if(redirectURI!=null) {
			model.addAttribute(ConstantValue.REDIRECT_URI, redirectURI);
		}

		if (!SessionDao.instance.validCSRFToken(SessionDao.instance.getfromRequest_CSRFtoken(request))) {
			log.warn("action - CSRFtoken verification failed. Redirecting to login.");
			model.addAttribute(ConstantValue.PASSWORD_CHANGE_ERROR, "Could not change password - CSRFtoken missing or incorrect");
	
			SessionDao.instance.addModel_LOGO_URL(model);
			SessionDao.instance.addModel_CSRFtoken(model);
	        SessionDao.instance.setCSP(response);
	        SessionDao.instance.addModel_MYURI(model);
	        SessionDao.instance.addModel_WHYDAH_VERSION(model);        
			SessionDao.instance.addModel_LoginTypes(model);
			CookieManager.clearUserTokenCookies(request, response);
			return "/sso/login";

		}
		
		SessionDao.instance.addModel_CSRFtoken(model);
		
		
		PasswordChangeToken passwordChangeToken = getTokenFromPath(request);
		if (!passwordChangeToken.isValid()) {
			return "changepasswordtokentimedout";
		}
		model.addAttribute("username", passwordChangeToken.getUser());
		
		String newpassword = request.getParameter("newpassword");
		if(!Password.isValid(newpassword)) {
			List<String> invalidChars = Password.getInValidCharacters(newpassword);
			if(invalidChars.size()>0) {
				model.addAttribute("error", "Password contains invaid characters:" + String.join(" ", invalidChars) + ". Please try another password.");
			} else {
				model.addAttribute("error", "Password must be 4-128 characters. Please try another password.");
			}
			
			model.addAttribute("token", passwordChangeToken.getToken());
			return "changepassword";
		}
		
		
		//        WebResource uibWR = uibClient.resource(uibServiceUri).path("/password/" + tokenServiceClient.getMyAppTokenID() + "/reset/username/" + passwordChangeToken.getUser() + "/newpassword/" + passwordChangeToken.getToken());
		WebResource uasWR = uasClient.resource(uasServiceUri).path(SessionDao.instance.getServiceClient().getMyAppTokenID() + "/auth/password/reset/username/" + passwordChangeToken.getUser() + "/newpassword/" + passwordChangeToken.getToken());
		log.trace("doChangePasswordFromLink was called. Calling UAS with url " + uasWR.getURI());

		ClientResponse uasResponse = uasWR.type(MediaType.APPLICATION_JSON).post(ClientResponse.class, "{\"newpassword\":\"" + newpassword + "\"}");
		
		if (uasResponse.getStatus() != ClientResponse.Status.OK.getStatusCode()) {
			String error = uasResponse.getEntity(String.class);
			log.error(error);
			if (uasResponse.getStatus() == ClientResponse.Status.NOT_ACCEPTABLE.getStatusCode()) {
				model.addAttribute("error", "The password you entered was found to be too weak. Please try another password.");
			} else {
				model.addAttribute("error", error + "\nusername:" + passwordChangeToken.getUser());
			}
			model.addAttribute("token", passwordChangeToken.getToken());
			return "changepassword";
		}

		//try to log the user on
		UserCredential user = new UserNameAndPasswordCredential(passwordChangeToken.getUser(), newpassword);
		String userTicket = UUID.randomUUID().toString();
		String userTokenXml = SessionDao.instance.getServiceClient().getUserToken(user, userTicket);
        //attach to browser's cookie
		String userTokenId = UserTokenXpathHelper.getUserTokenId(userTokenXml);
        Integer tokenRemainingLifetimeSeconds = WhydahServiceClient.calculateTokenRemainingLifetimeInSeconds(userTokenXml);
        // signed in by the password change, not by the sign-in form: no "keep me signed in" choice was made
        CookieManager.createAndSetUserTokenCookie(userTokenId, tokenRemainingLifetimeSeconds, false, request, response);
		
		if(redirectURI!=null && !redirectURI.equals("welcome")) {			
			if (userTokenXml != null) {
				redirectURI = SessionDao.instance.getServiceClient().appendTicketToRedirectURI(redirectURI, userTicket);    		
			}
		} else {
			redirectURI = "/sso/welcome";
		}


		model.addAttribute(ConstantValue.REDIRECT, redirectURI);
		log.info("login - Redirecting to {}", redirectURI);
		SessionDao.instance.addModel_CSRFtoken(model);
		return "action";
	}

	private PasswordChangeToken getTokenFromPath(HttpServletRequest request) {
		String path = request.getPathInfo();
		String tokenString = path.substring(path.lastIndexOf('/') + 1);
		return new PasswordChangeToken(tokenString);
	}

	public static String sanitize(String string) {
		if (string == null || string.length() < 3) {
			return string;
		}
		return string
				.replaceAll("(?i)%3c%2fnoscript%3e", "")   // case 1
				.replaceAll("(?i)%2fscript%3e", "")   // case 1
				.replaceAll("(?i)<script.*?>.*?</script.*?>", "")   // case 1
				.replaceAll("(?i)<.*?javascript:.*?>.*?</.*?>", "") // case 2
				.replaceAll("(?i)<.*?\\s+on.*?>.*?</.*?>", "")     // case 3
				.replaceAll("alert", "")    // alerts
				.replaceAll("prompt", "")    // prompt
				.replaceAll("confirm", "");  // confirms
	}


	public static String sanitizeUsername(String string) {
		if (string == null || string.length() < 3) {
			return string;
		}
		return string
				.replaceAll("(?i)%3c%2fnoscript%3e", "")   // case 1
				.replaceAll("(?i)%2fscript%3e", "")   // case 1
				.replaceAll("(?i)<script.*?>.*?</script.*?>", "")   // case 1
				.replaceAll("(?i)<.*?javascript:.*?>.*?</.*?>", "") // case 2
				.replaceAll("(?i)<.*?script:.*?>.*?</.*?>", "") // case 2
				.replaceAll("(?i)<.*?\\s+on.*?>.*?</.*?>", "")     // case 3
				.replaceAll("alert", "")    // alerts
				.replaceAll("prompt", "")    // prompt
				.replaceAll("confirm", "");  // confirms
	}

}

