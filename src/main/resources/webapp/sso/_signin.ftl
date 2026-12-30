<#-- Shared layout for the sign-in pages. Use with: <#import "_signin.ftl" as si> ... <@si.page title="..."> ... </@si.page>
     Every value from the request is printed with ?html (or ?url inside a link). -->

<#macro page title>
<!DOCTYPE html>
<html lang="en">
<head>
    <meta charset="utf-8"/>
    <meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover"/>
    <meta name="robots" content="noindex"/>
    <title>${title?html} · Whydah</title>
    <link href="https://fonts.googleapis.com/css2?family=Roboto:wght@400;500;700&display=swap" rel="stylesheet" type="text/css">
    <link rel="stylesheet" href="/sso/css/signin.css?v=1" type="text/css"/>
    <link rel="icon" href="/sso/images/favicon.ico" type="image/x-icon"/>
</head>
<body class="si">
<main class="si-page">
    <div class="si-wrap">
        <div class="si-logo"><img src="${(logoURL!'/sso/images/whydah-logo-wide.png')?html}" alt="Whydah"/></div>
        <#nested>
        <p class="si-foot">Whydah single sign-on</p>
    </div>
</main>
<script src="/sso/js/show-password.js?v=1"></script>
<script src="/sso/js/signin.js?v=1"></script>
<script src="/sso/js/passkey.js?v=1"></script>
</body>
</html>
</#macro>

<#-- "Back to <app>" (or "Cancel" for an OAuth2 sign-in), hidden when the page was opened directly. -->
<#macro back>
    <#assign r = redirectURI!"">
    <#if r?contains("oauth2/user?oauth_session=")>
        <a class="si-back" href="${(r + '&cancelled=true')?html}"><@arrow/><span>Cancel</span></a>
    <#elseif r?has_content && r != "welcome">
        <a class="si-back" href="${r?html}"><@arrow/><span>Back to ${(appName!"the app")?html}</span></a>
    </#if>
</#macro>

<#macro backToSignIn label="Back to sign in">
    <a class="si-back" href="/sso/login<#if redirectURI?? && redirectURI?has_content>?redirectURI=${redirectURI?url('UTF-8')}</#if>"><@arrow/><span>${label}</span></a>
</#macro>

<#macro arrow><svg width="16" height="16" viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M10 3 5 8l5 5"/></svg></#macro>

<#macro alert text>
    <div class="si-alert" role="alert">
        <svg width="18" height="18" viewBox="0 0 20 20" fill="currentColor" aria-hidden="true"><path d="M10 1.7a8.3 8.3 0 1 0 0 16.6 8.3 8.3 0 0 0 0-16.6Zm-.9 4.5h1.8v5.2H9.1V6.2Zm0 6.6h1.8v1.8H9.1v-1.8Z"/></svg>
        <span>${text?trim?html}</span>
    </div>
</#macro>

<#-- A message page: round icon, title, text, then the buttons passed in as nested content. kind: ok | info | warn -->
<#-- text is HTML the caller has already escaped -->
<#macro message kind icon heading text>
    <section class="si-card si-msg" aria-labelledby="si-t">
        <div class="si-big ${kind}"><@icons name=icon/></div>
        <h1 id="si-t">${heading}</h1>
        <p class="si-sub">${text}</p>
        <div class="si-stack"><#nested></div>
    </section>
</#macro>

<#macro icons name>
    <#if name == "mail"><svg width="30" height="30" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><rect x="3" y="5" width="18" height="14" rx="2"/><path d="m3 7 9 6 9-6"/></svg>
    <#elseif name == "ok"><svg width="30" height="30" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m5 12.5 4.5 4.5L19 7.5"/></svg>
    <#elseif name == "clock"><svg width="30" height="30" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="12" cy="12" r="9"/><path d="M12 7v5l3 2"/></svg>
    <#elseif name == "search"><svg width="30" height="30" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="11" cy="11" r="7"/><path d="m20 20-4-4"/></svg>
    <#else><svg width="30" height="30" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M12 3 2 20h20L12 3Z"/><path d="M12 10v4M12 17h.01"/></svg>
    </#if>
</#macro>

<#-- "Continue with ..." buttons. signup=true uses the register page's Microsoft rule (signuppageMicrosoftOn). -->
<#function anyProvider signup>
    <#if (oidcProviderVippsEnabled!false) == true || (oidcProviderGoogleEnabled!false) == true || (oidcProviderAzureadEnabled!false) == true><#return true></#if>
    <#if (microsoftLoginEnabled!false) == true && (!signup || (signuppageMicrosoftOn!false) == true)><#return true></#if>
    <#list (whydahLoginIntegrationProviders![]) as p><#if p.enabled == true><#return true></#if></#list>
    <#return false>
</#function>

<#macro redirectField><#if redirectURI??><input type="hidden" name="redirectURI" value="${redirectURI?html}"/></#if></#macro>

<#macro providers signup=false>
    <#if anyProvider(signup)>
    <div class="si-or">or</div>
    <div class="si-prov">
        <#if (oidcProviderVippsEnabled!false) == true>
            <a class="si-provlink" href="/sso/vipps/login" style="border:0;padding:0"><img class="vipps" alt="Log in with Vipps" src="/sso/images/vipps-login.svg"/></a>
        </#if>
        <#if (oidcProviderGoogleEnabled!false) == true>
            <form action="/sso/google/login" name="google/login" method="post">
                <@redirectField/><input type="hidden" name="loginusername" value=""/>
                <button type="submit"><span class="icon" style="background: url('/sso/images/g-normal.png') no-repeat"></span>Continue with Google</button>
            </form>
        </#if>
        <#if (oidcProviderAzureadEnabled!false) == true>
            <form action="/sso/azuread/login" name="azuread/login" method="post">
                <@redirectField/>
                <button type="submit"><span class="icon" style="background: url('/sso/images/microsoft-normal.png') no-repeat"></span>Continue with Microsoft</button>
            </form>
        </#if>
        <#if (microsoftLoginEnabled!false) == true && !signup>
            <form action="/sso/aadlogin" name="aadlogin" method="post">
                <@redirectField/>
                <button type="submit"><span class="icon" style="background: url('/sso/images/microsoft-normal.png') no-repeat"></span>Continue with Microsoft</button>
            </form>
        </#if>
        <#if (microsoftLoginEnabled!false) == true && signup && (signuppageMicrosoftOn!false) == true>
            <form action="/sso/aadprelogin" name="aadprelogin" method="post">
                <@redirectField/>
                <button type="submit"><span class="icon" style="background: url('/sso/images/microsoft-normal.png') no-repeat"></span>Sign up with Microsoft</button>
            </form>
        </#if>
        <#list (whydahLoginIntegrationProviders![]) as provider>
            <#if provider.enabled == true>
            <form action="/sso/${provider.provider?html}/login" method="post">
                <@redirectField/><input type="hidden" name="loginusername" value=""/>
                <button type="submit">
                    <#if provider.logo?? && provider.logo?has_content>
                        <#if provider.logo?starts_with("data:image") || provider.logo?starts_with("http")>
                            <span class="icon" style="background: url('${provider.logo?html}') no-repeat"></span>
                        <#else>
                            <span class="icon" style="background: url('/sso/images/${provider.logo?html}') no-repeat"></span>
                        </#if>
                    </#if>
                    Continue with ${provider.displayText?html}
                </button>
            </form>
            </#if>
        </#list>
    </div>
    </#if>
</#macro>
