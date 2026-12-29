package net.whydah.sso.useradmin;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URI;
import java.util.UUID;

import javax.ws.rs.core.UriBuilder;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.RequestMapping;

import com.sun.jersey.api.client.Client;
import com.sun.jersey.api.client.WebResource;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import net.whydah.sso.authentication.CookieManager;
import net.whydah.sso.commands.adminapi.user.CommandAddUser;
import net.whydah.sso.commands.adminapi.user.CommandResetUserPassword;
import net.whydah.sso.config.AppConfig;
import net.whydah.sso.dao.ConstantValue;
import net.whydah.sso.dao.SessionDao;
import net.whydah.sso.ddd.model.user.Email;
import net.whydah.sso.errorhandling.AppException;
import net.whydah.sso.user.mappers.UserIdentityMapper;
import net.whydah.sso.user.types.UserIdentity;

@Controller
public class NewUserController {

	private static final Logger log = LoggerFactory.getLogger(NewUserController.class);
	private static final Client uasClient = Client.create();
	private URI uasServiceUri;

	//private final WhydahServiceClient tokenServiceClient = new WhydahServiceClient();
	//String LOGOURL = "/sso/images/site-logo.png";

	public NewUserController() throws IOException {
		//        Properties properties = AppConfig.readProperties();
		//        String MY_APP_URI = properties.getProperty("myuri");
		//        LOGOURL = properties.getProperty("logourl");
		uasServiceUri = UriBuilder.fromUri(AppConfig.readProperties().getProperty("useradminservice")).build();

	}

	@RequestMapping("/signup")
	public String signup(HttpServletRequest request, HttpServletResponse response, Model model) throws MalformedURLException {
		if (!SessionDao.instance.isLoginTypeEnabled(ConstantValue.SIGNUPENABLED)) {
			return "login";
		}
		log.trace("/signup entry");
		
		//model.addAttribute("logoURL", LOGOURL);
		//model.addAttribute(SessionHelper.CSRFtoken, SessionHelper.getCSRFtoken());
		SessionDao.instance.addModel_CSRFtoken(model);
		SessionDao.instance.setCSP(response);

		SessionDao.instance.addModel_LOGO_URL(model);

		String redirectURI = SessionDao.instance.getFromRequest_RedirectURI(request);
		model.addAttribute(ConstantValue.REDIRECT_URI, redirectURI);
		String appName = SessionDao.instance.getApplicationNameFor(redirectURI);
		if (appName != null) model.addAttribute("appName", appName);

		String username = request.getParameter("username");
		String email = request.getParameter("useremail");
		String firstName = request.getParameter("firstname");
		String lastName = request.getParameter("lastname");
		String cellPhone = request.getParameter("cellphone");
		
		log.trace("signup requested user - email: {} and username: {}", email, username);
		if (email != null && Email.isValid(email) && username != null && firstName !=null && lastName !=null) {
			
			UserIdentity signupUser = new UserIdentity(UUID.randomUUID().toString());
			signupUser.setUsername(username.trim());
			if (firstName != null) {
				firstName = firstName.trim();
			}
			signupUser.setFirstName(firstName);
			if (lastName != null) {
				lastName = lastName.trim();
			}
			signupUser.setLastName(lastName);
			if (cellPhone != null) {
				cellPhone = cellPhone.trim();
			}
			signupUser.setCellPhone(cellPhone);
			if (email != null) {
				email = email.trim();
			}
			signupUser.setEmail(email);

			signupUser.setPersonRef(UUID.randomUUID().toString());
			
			String userJson = UserIdentityMapper.toJsonWithoutUID(signupUser);

			if (!SessionDao.instance.validCSRFToken(SessionDao.instance.getfromRequest_CSRFtoken(request))) {
				log.warn("action - CSRFtoken verification failed. Redirecting to login.");
				//ModelHelper.setEnabledLoginTypes(model);
				SessionDao.instance.addModel_LoginTypes(model);
				SessionDao.instance.addModel_CSRFtoken(model);
				return "login";
			}

			try {
				WebResource uasWR = uasClient.resource(uasServiceUri).path(SessionDao.instance.getServiceClient().getMyAppTokenID()).path("signup");//.path("signup");
				log.debug("signup was called. Calling UAS with url " + uasWR.getURI());

				
				// Move to new hystrix userAdd command
				CommandAddUser userAddRoleResultCmd = new CommandAddUser(uasServiceUri, SessionDao.instance.getServiceClient().getMyAppTokenID(), SessionDao.instance.getUserAdminToken().getUserTokenId(), userJson) {
					
					@Override
					protected void onFailed(String responseBody, int statusCode) {
						AppException error = AppException.getAppException(responseBody); 
						if(error.getMessage().equalsIgnoreCase("ConflictException")) {
							model.addAttribute("error", "Username is already taken. Try another name" );
						} else {
							model.addAttribute("error", error.getMessage());
						}
						
					}
				};
				String userAddRoleResult = userAddRoleResultCmd.execute();
				
				if (userAddRoleResult != null && userAddRoleResult.length() > 4) {
					new CommandResetUserPassword(uasServiceUri, SessionDao.instance.getServiceClient().getMyAppTokenID(), username).execute();


					if (redirectURI != null && redirectURI.length() > 10) {


						SessionDao.instance.addRedirectURIForNewUser(username, redirectURI);

					}

					model.addAttribute("username", username);
					SessionDao.instance.addModel_LoginTypes(model);
					SessionDao.instance.addModel_CSRFtoken(model);
					return "signup_result";

				}

			

			} catch (Exception e) {
				log.error("Unkonwn error.", e);
				model.addAttribute("error", "Internal server error - " + e.getMessage());

			}

		} else if(username == null) {
			//nothing to do. First time loading
			
		} else {
			if(!Email.isValid(email)) {
				model.addAttribute("error", "Email is invalid" );
			} else {
				model.addAttribute("error", "Missing fields (*) required!" );
			}
		}
		model.addAttribute("username", username == null?"":username);
		model.addAttribute("useremail", email == null? "":email);
		model.addAttribute("firstname", firstName == null?"":firstName);
		model.addAttribute("lastname", lastName ==null?"":lastName);
		model.addAttribute("cellphone", cellPhone==null?"":cellPhone);
		//ModelHelper.setEnabledLoginTypes(model);
		SessionDao.instance.addModel_LoginTypes(model);
		CookieManager.clearUserTokenCookies(request, response);
		//model.addAttribute(SessionHelper.CSRFtoken, SessionHelper.getCSRFtoken());
		SessionDao.instance.addModel_CSRFtoken(model);
		response.setContentType("text/html;charset=UTF-8");
		return "newuser";
	}
//
//	@RequestMapping("/createnewuser")
//	public String createNewUser(HttpServletRequest request, HttpServletResponse response, Model model) throws Exception {
//		if (!SessionDao.instance.isLoginTypeEnabled(ConstantValue.SIGNUPENABLED)) {
//			return "login";
//		}
//		log.trace("/createnewuser entry");
//		//model.addAttribute("logoURL", LOGOURL);
//		//model.addAttribute(SessionHelper.CSRFtoken, SessionHelper.getCSRFtoken());
//		SessionDao.instance.addModel_LOGO_URL(model);
//		SessionDao.instance.addModel_CSRFtoken(model);
//		SessionDao.instance.setCSP(response);
//
//
//		//String fbId = "";
//		//String username = "user";
//		UserCredential userCredential = new UserCredential() {
//			@Override
//			public String toXML() {
//				return """
//						<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\s
//						 \
//						<usercredential>
//						    <params>
//						        <fbId>\
//						</fbId>
//						        <username>\
//						user\
//						</username>
//						    </params>\s
//						</usercredential>
//						""";
//			}
//		};
//
//
//		String userTokenXml = SessionDao.instance.getServiceClient().createAndLogonUser(null, "", "");
//		if (userTokenXml == null) {
//			log.error("createAndLogonUser failed. Redirecting to login page.");
//			String redirectURI = "";
//			model.addAttribute("redirectURI", redirectURI);
//			model.addAttribute("loginError", "Login error: Could not create or authenticate user.");
//			//ModelHelper.setEnabledLoginTypes(model);
//			SessionDao.instance.addModel_LoginTypes(model);
//			return "login";
//		}
//		String clientRedirectURI = request.getParameter("redirectURI");
//		//model.addAttribute("logoURL", LOGOURL);
//		SessionDao.instance.addModel_LOGO_URL(model);
//
//		if (clientRedirectURI == null || clientRedirectURI.length() < 3) {
//			model.addAttribute("redirect", "welcome");
//		} else {
//			model.addAttribute("redirect", clientRedirectURI);
//		}
//		return "action";
//	}
//
//	private void printParams(HttpServletRequest req) {
//		Enumeration<String> parameterNames = req.getParameterNames();
//		while (parameterNames.hasMoreElements()) {
//			String logString = "";
//			String paramName = parameterNames.nextElement();
//			logString = logString + paramName + " - ";
//			String[] paramValues = req.getParameterValues(paramName);
//			for (int i = 0; i < paramValues.length; i++) {
//				String paramValue = paramValues[i];
//				logString = logString + paramValue;
//			}
//			log.trace("signup - request params: " + logString);
//		}
//	}

}
