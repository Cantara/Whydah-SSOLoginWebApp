package net.whydah.sso.authentication;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.junit.BeforeClass;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import net.whydah.sso.config.ApplicationMode;

/** "Keep me signed in": ticked = the sign-in survives closing the browser; unticked = it does not. */
public class KeepMeSignedInTest {

    private static final int LIFETIME = 3600;

    @BeforeClass
    public static void devMode() {
        // CookieManager reads the app config when loaded, which needs a mode (as the other server tests set)
        System.setProperty(ApplicationMode.IAM_MODE_KEY, ApplicationMode.DEV);
    }
    private final String tokenId = UUID.randomUUID().toString();

    private static HttpServletRequest request(Cookie[] cookies, String... rememberValues) {
        HttpServletRequest r = mock(HttpServletRequest.class);
        when(r.getCookies()).thenReturn(cookies);
        when(r.getParameterValues(CookieManager.REMEMBER_ME_PARAMETER)).thenReturn(rememberValues.length == 0 ? null : rememberValues);
        return r;
    }

    private static Map<String, Cookie> sent(HttpServletResponse response) {
        ArgumentCaptor<Cookie> c = ArgumentCaptor.forClass(Cookie.class);
        verify(response, atLeastOnce()).addCookie(c.capture());
        Map<String, Cookie> m = new HashMap<>();
        for (Cookie k : c.getAllValues()) m.put(k.getName(), k);
        return m;
    }

    @Test
    public void readsTheCheckboxTheWayTheFormSendsIt() {
        assertTrue(CookieManager.isRememberMeRequested(request(null, "0", "1")));
        assertFalse(CookieManager.isRememberMeRequested(request(null, "0")));
        assertFalse(CookieManager.isRememberMeRequested(request(null)));
    }

    @Test
    public void tickedKeepsTheSignInAfterTheBrowserCloses() {
        HttpServletResponse res = mock(HttpServletResponse.class);
        CookieManager.createAndSetUserTokenCookie(tokenId, LIFETIME, true, request(null), res);
        Map<String, Cookie> c = sent(res);
        assertEquals(LIFETIME, c.get(CookieManager.USER_TOKEN_REFERENCE_NAME).getMaxAge());
        Cookie marker = c.get(CookieManager.REMEMBER_ME_COOKIE_NAME);
        assertEquals("1", marker.getValue());
        assertEquals(LIFETIME, marker.getMaxAge());
        assertTrue(marker.isHttpOnly());
    }

    @Test
    public void untickedIsABrowserSessionCookieAndForgetsAnEarlierChoice() {
        HttpServletResponse res = mock(HttpServletResponse.class);
        CookieManager.createAndSetUserTokenCookie(tokenId, LIFETIME, false, request(null), res);
        Map<String, Cookie> c = sent(res);
        assertEquals(-1, c.get(CookieManager.USER_TOKEN_REFERENCE_NAME).getMaxAge());
        assertEquals(0, c.get(CookieManager.REMEMBER_ME_COOKIE_NAME).getMaxAge());
    }

    @Test
    public void theSignInCookieIsHttpOnly() {
        HttpServletResponse res = mock(HttpServletResponse.class);
        CookieManager.createAndSetUserTokenCookie(tokenId, LIFETIME, false, request(null), res);
        Cookie c = sent(res).get(CookieManager.USER_TOKEN_REFERENCE_NAME);
        assertTrue(c.isHttpOnly());
        HttpServletResponse cleared = mock(HttpServletResponse.class);
        CookieManager.clearUserTokenCookies(request(null), cleared);
        assertTrue(sent(cleared).get(CookieManager.USER_TOKEN_REFERENCE_NAME).isHttpOnly());
    }

    @Test
    public void providerSignInsKeepTheirOldBehaviour() {
        HttpServletResponse res = mock(HttpServletResponse.class);
        CookieManager.createAndSetUserTokenCookie(tokenId, LIFETIME, request(null), res);
        assertEquals(LIFETIME, sent(res).get(CookieManager.USER_TOKEN_REFERENCE_NAME).getMaxAge());
    }

    @Test
    public void refreshKeepsTheChoiceMadeAtSignIn() {
        HttpServletResponse remembered = mock(HttpServletResponse.class);
        CookieManager.updateUserTokenCookie(tokenId, LIFETIME,
                request(new Cookie[] { new Cookie(CookieManager.REMEMBER_ME_COOKIE_NAME, "1") }), remembered);
        assertEquals(LIFETIME, sent(remembered).get(CookieManager.USER_TOKEN_REFERENCE_NAME).getMaxAge());

        HttpServletResponse session = mock(HttpServletResponse.class);
        CookieManager.updateUserTokenCookie(tokenId, LIFETIME, request(new Cookie[0]), session);
        Map<String, Cookie> c = sent(session);
        assertEquals(-1, c.get(CookieManager.USER_TOKEN_REFERENCE_NAME).getMaxAge());
        assertFalse("a refresh must not turn a session sign-in into a remembered one", c.containsKey(CookieManager.REMEMBER_ME_COOKIE_NAME));
    }

    @Test
    public void signingOutAlsoForgetsTheChoice() {
        HttpServletResponse res = mock(HttpServletResponse.class);
        CookieManager.clearUserTokenCookies(request(null), res);
        Cookie marker = sent(res).get(CookieManager.REMEMBER_ME_COOKIE_NAME);
        assertNotNull(marker);
        assertEquals(0, marker.getMaxAge());
    }
}
