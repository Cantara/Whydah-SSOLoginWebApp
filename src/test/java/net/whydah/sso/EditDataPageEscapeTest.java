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
 * The CRM edit page (editdata.ftl) prints what the user typed into their CRM record: names, phone numbers,
 * email addresses, delivery addresses and the labels they are stored under. Every one must come out
 * HTML-escaped, and the form must carry the CSRF token the POST handler checks.
 */
public class EditDataPageEscapeTest {

    private static final Configuration CFG = new Configuration(Configuration.DEFAULT_INCOMPATIBLE_IMPROVEMENTS);
    static {
        CFG.setTemplateLoader(new ClassTemplateLoader(EditDataPageEscapeTest.class, "/webapp/sso/"));
        CFG.setDefaultEncoding("UTF-8");
    }

    private static final String EVIL = "\"><script>alert(1)</script>";
    private static final String EVIL_ESCAPED = "&quot;&gt;&lt;script&gt;alert(1)&lt;/script&gt;";

    private static Map<String, Object> entry(String key, String value) {
        Map<String, Object> m = new HashMap<>();
        m.put(key, value + EVIL);
        m.put("verified", Boolean.FALSE);
        return m;
    }

    private static Map<String, Object> model() {
        String label = "home" + EVIL;
        Map<String, Object> c = new HashMap<>();
        c.put("firstname", "first" + EVIL);
        c.put("middlename", "middle" + EVIL);
        c.put("lastname", "last" + EVIL);
        c.put("defaultPhoneLabel", label);
        c.put("defaultEmailLabel", label);
        c.put("defaultAddressLabel", label);
        c.put("phonenumbers", Map.of(label, entry("phonenumber", "phone")));
        c.put("emailaddresses", Map.of(label, entry("emailaddress", "email")));
        Map<String, Object> adr = new HashMap<>();
        for (String k : new String[] {"addressLine1", "addressLine2", "postalcode", "postalcity"}) {
            adr.put(k, k + EVIL);
        }
        c.put("deliveryaddresses", Map.of(label, adr));
        Map<String, Object> m = new HashMap<>();
        m.put("CRMcustomer", c);
        m.put("CSRFtoken", "csrf-123");
        m.put("loginError", "error" + EVIL);
        return m;
    }

    private static String render(Map<String, Object> model) throws Exception {
        Template t = CFG.getTemplate("editdata.ftl");
        StringWriter w = new StringWriter();
        t.process(model, w);
        return w.toString();
    }

    @Test
    public void everyCrmFieldIsEscapedOnce() throws Exception {
        String h = render(model());
        assertFalse("editdata prints a value unescaped", h.contains("<script>alert(1)"));
        assertTrue("should start with the doctype", h.startsWith("<!DOCTYPE html>"));
        for (String f : new String[] {"first", "middle", "last", "phone", "email", "addressLine1", "addressLine2",
                "postalcode", "postalcity", "home", "error"}) {
            assertTrue(f + " missing or not escaped", h.contains(f + EVIL_ESCAPED));
        }
        assertFalse("escaped twice", h.contains("&amp;quot;"));
        assertTrue("default phone still checked", h.contains("name=\"defaultphone\" type=\"radio\" value=\"home" + EVIL_ESCAPED + "\" checked"));
    }

    @Test
    public void formCarriesTheCsrfToken() throws Exception {
        String h = render(model());
        assertTrue(h.contains("<form action=\"crmdata\" method=\"post\">"));
        assertTrue(h.contains("name=\"CSRFtoken\" type=\"hidden\" value=\"csrf-123\""));
    }
}
