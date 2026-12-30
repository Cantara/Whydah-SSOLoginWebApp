<#import "_signin.ftl" as si>
<@si.page title="Sign in">
    <section class="si-card" aria-labelledby="si-t">
        <@si.back/>
        <h1 id="si-t">Sign in</h1>
        <#if appName?? && appName?has_content>
            <p class="si-sub">to continue to <strong>${appName?html}</strong></p>
        </#if>
        <#if loginError?? && loginError?has_content>
            <@si.alert text=loginError/>
        </#if>

        <#if userpasswordLoginEnabled == true>
        <form action="/sso/action" class="si-form" name="getusertoken" method="post" data-busy="Signing in…">
            <div class="si-field">
                <label for="user_session_login">Username</label>
                <input id="user_session_login" name="user" type="text" autocomplete="username" autocapitalize="none" autocorrect="off" spellcheck="false" autofocus>
            </div>
            <div class="si-field">
                <label for="user_session_password">Password</label>
                <input id="user_session_password" name="password" type="password" autocomplete="current-password" data-caps>
                <p class="si-caps" hidden>Caps Lock is on.</p>
            </div>
            <input name="CSRFtoken" type="hidden" value="${(CSRFtoken!)?html}">
            <input type="hidden" name="redirectURI" value="${(redirectURI!"welcome")?html}">
            <div class="si-row">
                <label class="si-check">
                    <input name="user_session[remember_me]" type="hidden" value="0"/>
                    <input id="user_session_remember_me" name="user_session[remember_me]" type="checkbox" value="1"/>
                    Keep me signed in
                </label>
                <a href="/sso/resetpassword<#if redirectURI?? && redirectURI?has_content>?redirectURI=${redirectURI?url('UTF-8')}</#if>">Forgot password?</a>
            </div>
            <button class="si-btn" name="commit" type="submit" value="Login">Sign in</button>
        </form>
        </#if>

        <#if (passkeyLogin!false) == true>
        <#-- shown by passkey.js only in a browser that supports passkeys -->
        <div class="si-pk">
            <button class="si-btn alt" id="pk-login" type="button" hidden
                    data-csrf="${(CSRFtoken!)?html}" data-redirect="${(redirectURI!"welcome")?html}"><svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="8" cy="15" r="4"/><path d="m10.8 12.2 8.7-8.7M17 6l2.5 2.5M14.5 8.5 16.5 10.5"/></svg>Sign in with a passkey</button>
            <div class="si-alert" id="pk-error" role="alert" hidden>
                <svg width="18" height="18" viewBox="0 0 20 20" fill="currentColor" aria-hidden="true"><path d="M10 1.7a8.3 8.3 0 1 0 0 16.6 8.3 8.3 0 0 0 0-16.6Zm-.9 4.5h1.8v5.2H9.1V6.2Zm0 6.6h1.8v1.8H9.1v-1.8Z"/></svg>
                <span></span>
            </div>
        </div>
        </#if>

        <@si.providers/>
    </section>

    <#if signupEnabled == true>
        <p class="si-below">New here? <a href="/sso/signup<#if redirectURI?? && redirectURI?has_content>?redirectURI=${redirectURI?url('UTF-8')}</#if>">Create an account</a></p>
    </#if>

    <#if personasshortcutEnabled == true>
    <section class="si-card" aria-labelledby="si-p">
        <h1 id="si-p" style="font-size:18px">Test personas</h1>
        <p class="si-sub">Shortcuts for test environments.</p>
        <div class="si-personas">
        <#list personas>
            <#items as persona>
            <form action="/sso/action" class="personaform" name="getusertoken" method="post">
                <input name="user" type="hidden" value="${persona.userName?html}">
                <input name="password" type="hidden" value="${persona.password?html}">
                <input name="CSRFtoken" type="hidden" value="${(CSRFtoken!)?html}">
                <input type="hidden" name="redirectURI" value="${(redirectURI!"welcome")?html}">
                <input name="user_session[remember_me]" type="hidden" value="1"/>
                <button class="si-btn alt" name="commit" type="submit" value="Login">${persona.displayText?html}</button>
            </form>
            </#items>
        <#else>
            <p class="si-hint">No personas</p>
        </#list>
        </div>
    </section>
    </#if>
</@si.page>
