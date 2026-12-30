<#import "_signin.ftl" as si>
<#if (passkeyOffer!false) == true>
<#-- "Sign in faster next time?" after a password sign-in (PasskeyOffer). passkey.js skips it at once on a device
     that cannot make a passkey; every way out goes to passkeyContinue, which hands over with a fresh ticket. -->
<@si.page title="Sign in faster">
    <section class="si-card si-msg" id="pk-offer" aria-labelledby="si-t"
             data-csrf="${(CSRFtoken!)?html}" data-continue="${(passkeyContinue!"/sso/login")?html}">
        <div class="si-big info"><svg width="30" height="30" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="8" cy="15" r="4"/><path d="m10.8 12.2 8.7-8.7M17 6l2.5 2.5M14.5 8.5 16.5 10.5"/></svg></div>
        <h1 id="si-t">Sign in faster next time</h1>
        <p class="si-sub"><#if passkeyFirstName?? && passkeyFirstName?has_content>Hi ${passkeyFirstName?html}. </#if>Add a passkey and sign in with your face, fingerprint or screen lock instead of typing your password.</p>
        <div class="si-alert" id="pk-offer-error" role="alert" hidden>
            <svg width="18" height="18" viewBox="0 0 20 20" fill="currentColor" aria-hidden="true"><path d="M10 1.7a8.3 8.3 0 1 0 0 16.6 8.3 8.3 0 0 0 0-16.6Zm-.9 4.5h1.8v5.2H9.1V6.2Zm0 6.6h1.8v1.8H9.1v-1.8Z"/></svg>
            <span></span>
        </div>
        <p class="si-sub pk-offer-ok" id="pk-offer-ok" role="status" hidden></p>
        <div class="si-stack">
            <button class="si-btn" id="pk-offer-add" type="button">Add a passkey</button>
            <a class="si-btn alt" id="pk-offer-later" href="${(passkeyContinue!"/sso/login")?html}">Not now</a>
        </div>
        <p class="si-hint">You can add or remove passkeys any time under Account.</p>
    </section>
</@si.page>
<#else>
<!DOCTYPE html>
<html>
<head>
    <title>Whydah Redirection</title>
    <meta http-equiv="refresh" content="0;url=${(redirect!"/sso/welcome")?html}">
    <meta charset="utf-8"/>
    <meta name="viewport" content="width=device-width, initial-scale=1"/>
    <link rel="stylesheet" href="/sso/css/whydah.css" type="text/css"/>
    <link rel="shortcut icon" href="/sso/images/favicon.ico" type="image/x-icon"/>
    <link rel="icon" href="/sso/images/favicon.ico" type="image/x-icon"/>
</head>
<body>
    <div id="page-content">
        <#if SessionCheck??]
            <#if SessionCheck == true>
            </#if>
        <#else>
            <div id="logo">
                <img src="/sso/images/single-dot.gif" alt="Site logo"/>
                <#-- Never print the address: it can carry the one-time sign-in ticket, and on a phone it ran off the screen. -->
                <h2>One moment&hellip;</h2>
                <p><a href="${(redirect!"/sso/welcome")?html}">Continue</a></p>
            </div>
        </#if>
    </div>
</body>
</html>
</#if>
