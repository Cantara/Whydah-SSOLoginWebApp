package net.whydah.sso;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.StringWriter;
import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

import freemarker.cache.ClassTemplateLoader;
import freemarker.template.Configuration;
import freemarker.template.Template;

/**
 * The confirm pages print what the identity provider and the request hand us (username, name, email, phone,
 * error texts, hidden fields). Every one of them must come out HTML-escaped, and exactly once.
 */
public class ConfirmPagesEscapeTest {

    private static final Configuration CFG = new Configuration(Configuration.DEFAULT_INCOMPATIBLE_IMPROVEMENTS);
    static {
        CFG.setTemplateLoader(new ClassTemplateLoader(ConfirmPagesEscapeTest.class, "/webapp/sso/"));
        CFG.setDefaultEncoding("UTF-8");
    }

    private static final String EVIL = "\"><script>alert(1)</script>";
    private static final String EVIL_ESCAPED = "&quot;&gt;&lt;script&gt;alert(1)&lt;/script&gt;";

    private static Map<String, Object> model(String jwtClaimAsUserName) {
        Map<String, Object> m = new HashMap<>();
        m.put("logoURL", "/sso/images/logo.png");
        m.put("CSRFtoken", "csrf-123");
        m.put("redirectURI", "https://app.example.test/cb?a=1&b=2");
        m.put("provider", "vipps");
        m.put("service", "oidcProviderVipps");
        m.put("jwtClaimAsUserName", jwtClaimAsUserName);
        m.put("whydahOauth2Provider", "rebel" + EVIL);
        for (String k : new String[] {"username", "firstName", "lastName", "email", "cellPhone",
                "signupError", "confirmError", "loginErrorType", "clientId"}) {
            m.put(k, k + EVIL);
        }
        return m;
    }

    private static String render(String name, Map<String, Object> model) throws Exception {
        Template t = CFG.getTemplate(name + ".ftl");
        StringWriter w = new StringWriter();
        t.process(model, w);
        return w.toString();
    }

    private static void check(String page, String html, String... fields) {
        assertFalse(page + " prints a value unescaped", html.contains("<script>alert(1)"));
        assertTrue(page + " should start with the doctype", html.startsWith("<!DOCTYPE html>"));
        for (String f : fields) {
            assertTrue(page + ": " + f + " missing or not escaped", html.contains(f + EVIL_ESCAPED));
        }
        assertTrue(page + ": return address should be escaped exactly once",
                html.contains("value=\"https://app.example.test/cb?a=1&amp;b=2\""));
        assertFalse(page + ": return address escaped twice", html.contains("&amp;amp;"));
        assertTrue(page + ": CSRF field", html.contains("name=\"CSRFtoken\" type=\"hidden\" value=\"csrf-123\""));
    }

    @Test
    public void basicInfoEmailUser() throws Exception {
        String h = render("confirm_basicinfo", model("email"));
        check("confirm_basicinfo", h, "username", "firstName", "lastName", "email", "cellPhone", "signupError");
        assertTrue(h.contains("action=\"/sso/vipps/basicinfo_confirm\""));
    }

    @Test
    public void basicInfoPhoneUser() throws Exception {
        check("confirm_basicinfo", render("confirm_basicinfo", model("phone_number")),
                "username", "email", "cellPhone");
    }

    @Test
    public void basicInfoAzureAd() throws Exception {
        String h = render("confirm_basicinfo_azuread", model("email"));
        check("confirm_basicinfo_azuread", h, "username", "firstName", "lastName", "email", "cellPhone", "signupError", "rebel");
        assertTrue(h.contains("action=\"/sso/vipps/basicinfo_confirm\""));
        assertTrue("newRegister defaults to false", h.contains("name=\"newRegister\" type=\"hidden\" value=\"false\""));
        Map<String, Object> m = model("email");
        m.put("newRegister", "true");
        assertTrue(render("confirm_basicinfo_azuread", m).contains("name=\"newRegister\" type=\"hidden\" value=\"true\""));
    }

    @Test
    public void credential() throws Exception {
        String h = render("confirm_credential", model("email"));
        check("confirm_credential", h, "username", "clientId");
        assertTrue(h.contains("wrong loginErrorType" + EVIL_ESCAPED + "!"));
        assertTrue(h.contains("action=\"/sso/vipps/credential_confirm\""));
    }

    @Test
    public void credentialAzureAd() throws Exception {
        String h = render("confirm_credential_azuread", model("email"));
        check("confirm_credential_azuread", h, "username", "confirmError", "rebel");
        assertTrue(h.contains("action=\"/sso/vipps/credential_confirm\""));
    }
}
