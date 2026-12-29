<#import "_signin.ftl" as si>
<@si.page title="Create your account">
    <section class="si-card" aria-labelledby="si-t">
        <@si.backToSignIn/>
        <h1 id="si-t">Create your account</h1>
        <p class="si-sub"><#if appName?? && appName?has_content>to use <strong>${appName?html}</strong> and other apps that sign in with Whydah<#else>for the apps that sign in with Whydah</#if></p>
        <#if error?? && error?has_content><@si.alert text=error/></#if>

        <#-- no action: posts back to this address, as before -->
        <form method="POST" class="si-form" accept-charset="utf-8" data-busy="Creating account…">
            <input name="CSRFtoken" type="hidden" value="${(CSRFtoken!)?html}">
            <input type="hidden" name="redirectURI" value="${(redirectURI!"welcome")?html}"/>

            <div class="si-field">
                <label for="username">Username</label>
                <input id="username" name="username" type="text" required minlength="3" value="${(username!)?html}" autocomplete="username" autocapitalize="none" autocorrect="off" spellcheck="false" aria-describedby="username-hint">
                <p class="si-hint" id="username-hint">At least 3 characters. You'll use it to sign in.</p>
            </div>
            <div class="si-two">
                <div class="si-field">
                    <label for="firstname">First name</label>
                    <input id="firstname" name="firstname" type="text" required value="${(firstname!)?html}" autocomplete="given-name">
                </div>
                <div class="si-field">
                    <label for="lastname">Last name</label>
                    <input id="lastname" name="lastname" type="text" required value="${(lastname!)?html}" autocomplete="family-name">
                </div>
            </div>
            <div class="si-field">
                <label for="useremail">Email</label>
                <#if useremail?? && useremail?has_content>
                    <input id="useremail" name="useremail" type="email" value="${useremail?html}" readonly>
                <#else>
                    <input id="useremail" name="useremail" type="email" value="" required autocomplete="email" inputmode="email" spellcheck="false" aria-describedby="email-hint">
                    <p class="si-hint" id="email-hint">We'll send a link here to finish signing up.</p>
                </#if>
            </div>
            <div class="si-field">
                <label for="cellphone">Mobile <span class="si-opt">(optional)</span></label>
                <input id="cellphone" name="cellphone" type="tel" value="${(cellphone!)?html}" autocomplete="tel" inputmode="tel">
            </div>
            <button class="si-btn" name="commit" type="submit" value="Register">Create account</button>
        </form>

        <@si.providers signup=true/>
    </section>

    <p class="si-below">Already have an account? <a href="/sso/login<#if redirectURI?? && redirectURI?has_content>?redirectURI=${redirectURI?url('UTF-8')}</#if>">Sign in</a></p>
</@si.page>
