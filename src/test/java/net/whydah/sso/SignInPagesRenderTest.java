package net.whydah.sso;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import freemarker.cache.ClassTemplateLoader;
import freemarker.template.Configuration;
import freemarker.template.Template;

/**
 * Renders every redesigned sign-in page the way Spring's FreeMarker view does, with sample data, and checks
 * that the fields the server reads are still there, nothing from the request is printed unescaped, and the
 * optional parts appear only when they should. The HTML is also written to target/rendered/ for screenshots.
 */
public class SignInPagesRenderTest {

    private static final Configuration CFG = new Configuration(Configuration.DEFAULT_INCOMPATIBLE_IMPROVEMENTS);
    static {
        CFG.setTemplateLoader(new ClassTemplateLoader(SignInPagesRenderTest.class, "/webapp/sso/"));
        CFG.setDefaultEncoding("UTF-8");
    }

    private static final String EVIL = "\"><script>alert(1)</script>";

    private static Map<String, Object> base() {
        Map<String, Object> m = new HashMap<>();
        m.put("logoURL", "/sso/images/whydah-logo-wide.png");
        m.put("CSRFtoken", "csrf-123");
        m.put("userpasswordLoginEnabled", true);
        m.put("signupEnabled", true);
        m.put("personasshortcutEnabled", false);
        m.put("microsoftLoginEnabled", false);
        m.put("signuppageMicrosoftOn", false);
        m.put("whydahLoginIntegrationProviders", new ArrayList<>());
        return m;
    }

    private static Map<String, Object> provider(String id, String text) {
        Map<String, Object> p = new HashMap<>();
        p.put("provider", id);
        p.put("displayText", text);
        p.put("enabled", true);
        p.put("logo", "whydah.png");
        return p;
    }

    private static String render(String name, Map<String, Object> model, String saveAs) throws Exception {
        Template t = CFG.getTemplate(name + ".ftl");
        StringWriter w = new StringWriter();
        t.process(model, w);
        String html = w.toString();
        Path out = Path.of("target/rendered");
        Files.createDirectories(out);
        Files.writeString(out.resolve(saveAs + ".html"), html, StandardCharsets.UTF_8);
        return html;
    }

    private static void has(String html, String... parts) {
        for (String p : parts) assertTrue("missing " + p, html.contains(p));
    }

    private static void hasNot(String html, String... parts) {
        for (String p : parts) assertFalse("should not contain " + p, html.contains(p));
    }

    @Test
    public void signInFromAnApp() throws Exception {
        Map<String, Object> m = base();
        m.put("redirectURI", "https://whydahdev.cantara.no/pqc/callback");
        m.put("appName", "PQC-Showcase");
        String h = render("login", m, "signin-app");
        has(h, "to continue to <strong>PQC-Showcase</strong>", "Back to PQC-Showcase",
                "action=\"/sso/action\"", "name=\"user\"", "name=\"password\"", "name=\"CSRFtoken\" type=\"hidden\" value=\"csrf-123\"",
                "name=\"redirectURI\" value=\"https://whydahdev.cantara.no/pqc/callback\"", "name=\"commit\"", "value=\"Login\"",
                "name=\"user_session[remember_me]\"", "autocomplete=\"current-password\"", "autocomplete=\"username\"",
                "/sso/resetpassword?redirectURI=https%3A%2F%2Fwhydahdev.cantara.no%2Fpqc%2Fcallback", "Create an account");
        hasNot(h, "checked", "class=\"si-or\"", "autocomplete=\"off\"");
    }

    @Test
    public void signInOpenedDirectlyHasNoBackLink() throws Exception {
        Map<String, Object> m = base();
        m.put("redirectURI", "welcome");
        String h = render("login", m, "signin-direct");
        hasNot(h, "si-back", "to continue to");
    }

    @Test
    public void signInFromOAuth2OffersCancel() throws Exception {
        Map<String, Object> m = base();
        m.put("redirectURI", "https://whydahdev.cantara.no/oauth2/user?oauth_session=abc");
        String h = render("login", m, "signin-oauth2");
        has(h, ">Cancel<", "oauth_session=abc&amp;cancelled=true");
    }

    @Test
    public void signInWithErrorAndProviders() throws Exception {
        Map<String, Object> m = base();
        m.put("redirectURI", "welcome");
        m.put("loginError", "Wrong username or password " + EVIL);
        m.put("oidcProviderGoogleEnabled", true);
        m.put("microsoftLoginEnabled", true);
        m.put("oidcProviderVippsEnabled", true);
        m.put("whydahLoginIntegrationProviders", List.of(provider("rebel", "Rebel")));
        m.put("personasshortcutEnabled", true);
        m.put("personas", List.of(Map.of("userName", "anna", "password", "pw", "displayText", "Anna (tester)")));
        String h = render("login", m, "signin-providers");
        has(h, "role=\"alert\"", "class=\"si-or\"", "/sso/google/login", "/sso/aadlogin", "/sso/rebel/login", "Continue with Rebel",
                "/sso/vipps/login", "Test personas", "Anna (tester)");
        hasNot(h, "<script>alert(1)");
    }

    @Test
    public void signInWithAHostileReturnAddressIsEscaped() throws Exception {
        Map<String, Object> m = base();
        m.put("redirectURI", "https://x.example/" + EVIL);
        m.put("appName", "App " + EVIL);
        String h = render("login", m, "signin-hostile");
        hasNot(h, "<script>alert(1)");
    }

    @Test
    public void register() throws Exception {
        Map<String, Object> m = base();
        m.put("redirectURI", "https://whydahdev.cantara.no/pqc/");
        m.put("appName", "PQC-Showcase");
        m.put("username", "anna" + EVIL);
        String h = render("newuser", m, "register");
        has(h, "Create your account", "name=\"username\"", "name=\"firstname\"", "name=\"lastname\"", "name=\"useremail\"",
                "name=\"cellphone\"", "name=\"CSRFtoken\"", "name=\"redirectURI\"", "value=\"Register\"", "type=\"email\"", "type=\"tel\"",
                "autocomplete=\"given-name\"", "to use <strong>PQC-Showcase</strong>");
        hasNot(h, "(*)", "class=\"si-or\"", "<script>alert(1)");
        assertFalse("register form must post back to its own address", h.contains("<form method=\"POST\" class=\"si-form\" action="));
    }

    @Test
    public void registerResultAndError() throws Exception {
        Map<String, Object> m = base();
        m.put("redirectURI", "welcome");
        m.put("username", "anna");
        has(render("signup_result", m, "registered"), "Check your email", "<strong>anna</strong>");
        m.put("error", "Username is already taken. Try another name");
        has(render("signup_result", m, "registered-error"), "already taken", "Try again");
    }

    @Test
    public void forgotPasswordAndDone() throws Exception {
        Map<String, Object> m = base();
        m.put("redirectURI", "welcome");
        String h = render("resetpassword", m, "forgot");
        has(h, "Forgot your password?", "name=\"username\"", "name=\"CSRFtoken\"", "name=\"redirectURI\"", "Back to sign in");
        hasNot(h, "onclick");
        m.put("username", "anna");
        String d = render("resetpassworddone", m, "sent");
        has(d, "Check your email", "If there is an account called <strong>anna</strong>", "keeps working");
        hasNot(d, "has been reset");
    }

    @Test
    public void chooseNewPassword() throws Exception {
        Map<String, Object> m = base();
        m.put("username", "anna");
        m.put("token", "YW5uYToxMjM0NTY=");
        String h = render("changepassword", m, "newpw");
        has(h, "action=\"/sso/dochangepassword/YW5uYToxMjM0NTY=\"", "id=\"user_session_password\"", "id=\"user_session_password_2\"",
                "name=\"newpassword\"", "autocomplete=\"new-password\"", "data-pwpair", "name=\"CSRFtoken\"");
        hasNot(h, "you own safety");
        m.put("token", EVIL);
        hasNot(render("changepassword", m, "newpw-hostile"), "<script>alert(1)");
    }

    @Test
    public void messagePages() throws Exception {
        Map<String, Object> m = base();
        m.put("username", "anna");
        has(render("changedpassword", m, "changed"), "Password changed");
        has(render("changepasswordtokentimedout", m, "expired"), "This link has expired", "/sso/resetpassword");
        has(render("notfound", m, "notfound"), "Page not found", "Go to sign in");
        m.put("errorMessage", "The token service is not answering " + EVIL);
        String e = render("error", m, "oops");
        has(e, "Something went wrong", "The token service is not answering");
        hasNot(e, "<script>alert(1)", "cdn.tailwindcss.com");
    }

    @Test
    public void passkeyButtonOnlyWhenOffered() throws Exception {
        Map<String, Object> m = base();
        m.put("redirectURI", EVIL);
        m.put("passkeyLogin", true);
        String on = render("login", m, "login-passkey");
        has(on, "id=\"pk-login\"", "Sign in with a passkey", "data-csrf=\"csrf-123\"", "/sso/js/passkey.js", "id=\"pk-error\"");
        hasNot(on, "<script>alert(1)");
        m.put("passkeyLogin", false);
        hasNot(render("login", m, "login-no-passkey"), "id=\"pk-login\"");
        m.remove("passkeyLogin");
        hasNot(render("login", m, "login-passkey-unset"), "id=\"pk-login\"");
    }

    @Test
    public void passkeysCardOnTheAccountPageOnlyWhenOn() throws Exception {
        Map<String, Object> m = base();
        m.put("realname", "Anna Test");
        m.put("usertoken", "<usertoken><username>anna</username></usertoken>");
        m.put("passkeysOn", true);
        String on = render("welcome", m, "welcome-passkeys");
        has(on, "id=\"pk-card\"", "Add a passkey", "data-csrf=\"csrf-123\"", "/sso/js/passkey.js");
        m.put("passkeysOn", false);
        hasNot(render("welcome", m, "welcome-no-passkeys"), "id=\"pk-card\"");
    }

    @Test
    public void actionPageOffersAPasskeyOnlyWhenAsked() throws Exception {
        Map<String, Object> m = base();
        m.put("redirect", "https://whydahdev.cantara.no/pqc/callback?userticket=t-1");
        String plain = render("action", m, "action-plain");
        has(plain, "http-equiv=\"refresh\"", "One moment");
        hasNot(plain, "pk-offer");

        m.put("passkeyOffer", true);
        m.put("passkeyFirstName", EVIL);
        m.put("passkeyContinue", "/sso/login?redirectURI=" + EVIL);
        String offer = render("action", m, "action-offer");
        has(offer, "id=\"pk-offer\"", "Sign in faster next time", "Add a passkey", "Not now",
                "data-csrf=\"csrf-123\"", "/sso/js/passkey.js", "under Account");
        hasNot(offer, "http-equiv=\"refresh\"", "<script>alert(1)", "userticket=t-1");
    }

    @Test
    public void handOverPageEscapesTheRedirectInTheRefreshAndTheLink() throws Exception {
        Map<String, Object> m = base();
        m.put("redirect", "https://x.example/" + EVIL);
        String h = render("action", m, "handover-hostile");
        hasNot(h, "<script>alert(1)", "\"><script>");
        has(h, "http-equiv=\"refresh\"", "&quot;&gt;&lt;script&gt;");
    }

    @Test
    public void signOutFormEscapesTheReturnAddress() throws Exception {
        Map<String, Object> m = base();
        m.put("redirectURI", "https://x.example/" + EVIL);
        hasNot(render("logout", m, "logout-hostile"), "<script>alert(1)");
    }
}
