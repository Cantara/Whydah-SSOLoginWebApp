---
name: ssologinwebapp-ticket-based-login-handoff
description: Explains the `userticket` UUID handoff mechanism in SSOLoginWebApp — a one-shot token minted via `createTicketForUserTokenID`/`getUserToken(..., ticket)` and resolved via `getUserTokenByUserTicket`, used to carry a freshly-issued session across domains or app instances alongside or instead of the Whydah cookie. Use this when tracing or extending any `userticket` query-parameter flow, debugging a cross-domain redirect that loses the session, or touching `appendTicketToRedirectURI`/`prependTicketToRedirectURI`/`createTicketForUserTokenID` call sites.
---

# SSOLoginWebApp ticket-based login handoff

The Whydah cookie (`CookieManager`) only works within one cookie domain. To hand a
just-established session to a *different* domain or app instance — a redirect target,
an email link, another Whydah-protected app — this codebase passes a one-shot UUID,
the `userticket` query parameter, instead of (or alongside) the cookie. The receiving
side exchanges that UUID for the real `userTokenXml` via a WAS/STS lookup, so it never
needs to read the issuing domain's cookie.

## The three moving parts

1. **Mint**: `String userTicket = UUID.randomUUID().toString();` — always minted by the
   *issuer*, never read back from any input. Two mint sites:
   - At fresh login, passed straight into token issuance:
     `SessionDao.instance.getServiceClient().getUserToken(user, userTicket)`
     (`SSOLoginController.java:317-318`). WAS registers the ticket↔token mapping as part
     of issuing the token itself.
   - For an *already-existing* token (no new login happened), minted separately and
     bound after the fact via
     `getServiceClient().createTicketForUserTokenID(newTicket, userTokenId)`, e.g.
     `CRMCustomerController.java:514-519` (minting a fresh ticket for an
     email-verification redirect) and `CRMHelper.java:347-353` (binding a ticket before
     handing it to `CommandSendEmailVerificationToken(..., ticket, 30000)` — the `30000`
     there is the ticket's expiry in ms for that email-link use case).

2. **Attach to the redirect URL** as `?userticket=<uuid>`, always inserted as the
   *first* query parameter, not literally appended to the end — despite the method name:
   ```java
   // SSOLoginController.java:212-219 (private helper, confusingly named "prepend")
   String prependTicketToRedirectURI(String redirectURI, String userticket) {
       String[] parts = redirectURI.split("\\?", 2);
       return parts.length == 2
           ? parts[0] + "?userticket=" + userticket + "&" + parts[1]
           : parts[0] + "?userticket=" + userticket;
   }
   ```
   `LoginController.java:468-477` (OIDC flow) has its **own separate copy** of this exact
   logic, named `appendTicketToRedirectURI` — same body, same "prepend despite the name"
   behavior. The SDK's `WhydahServiceClient.appendTicketToRedirectURI` (called from
   `PasswordChangeController:194`, `FacebookLoginController:143`, `NetIQLoginController:147`,
   `GoogleSSOLoginController`, `WhydahOAuthSSOLoginController`, `AzureSSOLoginController`,
   and `SSOLoginController:354` itself) is a third, external implementation of the same
   idea. **If you're fixing a bug in ticket-URL construction, check all three** — they are
   not guaranteed to stay in sync, and `SSOLoginController.java` alone calls both its own
   local `prependTicketToRedirectURI` *and* the SDK's `appendTicketToRedirectURI` at
   different points in the same file.

   Every call site that appends a ticket first checks whether one is already present, to
   avoid stacking tickets on a redirect that already carries one:
   `redirectURI.toLowerCase().contains(ConstantValue.USERTICKET)` (`ConstantValue.USERTICKET
   = "userticket"`) — see `SSOLoginController.java:351` and the (currently `@Ignore`d)
   `RedirectURITest.java:29-34`, which documents the intended "do not overwrite ticket"
   check even though it isn't exercised by CI.

3. **Resolve on the receiving end** via
   `SessionDao.instance.getServiceClient().getUserTokenByUserTicket(ticket)` — a WAS/STS
   lookup, not a cookie read. Call sites: `SSOLoginController.java:66` (top of `/login`),
   `SessionDao.findUserTokenXMLFromSession` (`SessionDao.java:605`), and
   `CRMCustomerController.java:499,674`. The WAS REST shape backing this is visible in
   `CommandSTSLogonUserBySharedSecrect.java:43`: the ticket is a *path segment*,
   `user/{appTokenId}/{userticket}/get_usertoken_by_shared_secret`, not just a query value.

## Ticket beats cookie, but only if valid — the precedence rule

`SessionDao.findUserTokenXMLFromSession` (`SessionDao.java:578-634`) carries a block
comment, literally attributed in the source ("FROM totto's comment"), that states the
intended precedence and is worth reading verbatim when touching this method: ticket wins
over cookie *if the ticket is valid*; if the ticket is invalid, ignore it and fall back to
the cookie's `userTokenId`; only clear the cookie if the STS is actually reachable and the
token itself is invalid (never clear it just because the STS call threw, e.g. STS is
down). The code implements exactly this: try `getUserTokenByUserTicket` first, and only if
that returns `null` fall back to `getUserTokenByUserTokenID` from the cookie
(`SessionDao.java:603-611`).

## Tickets are one-shot, not a reusable session key

After a ticket is consumed via `getUserTokenByUserTicket`, the flow that needs to hand the
session off *again* (to a further redirect) mints a brand-new UUID rather than reusing the
one just consumed — see `CRMCustomerController.java:514-519`, where the ticket read at
line 495 is spent, and a `newTicket` is created for the next redirect at line 514. Treat an
incoming `userticket` as single-use; don't propagate the same UUID across more than one
hop.

## A real gotcha found while reading `SSOLoginController.login()`

In the GET `/login` branch that resolves an existing session purely from the **cookie**
(no incoming ticket needed to find the user), the code still calls
`createTicketForUserTokenID(userTicket, userTokenId)` and
`prependTicketToRedirectURI(redirectURI, userTicket)` at lines 98-109 to hand the session
off onward — but `userTicket` in that scope is still whatever
`request.getParameter("userticket")` returned at line 46, **not** a freshly minted UUID.
The only `UUID.randomUUID()` call in this file is at line 318, inside the separate
*password-login* branch. So: a browser that hits `GET /login` with a valid session cookie
but **no** incoming `userticket` parameter (the common case — most hits to `/login` are a
plain cookie-based bounce-through, not a ticket handoff) takes this branch with
`userTicket == null`, and `prependTicketToRedirectURI` will happily build
`...?userticket=null&...` into the outgoing redirect. Verify this against current
behavior before relying on it, and mint a fresh UUID here (the way the password-login
branch and the CRM flows do) if you're fixing it rather than reusing the request
parameter.
