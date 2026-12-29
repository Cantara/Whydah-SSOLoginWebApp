<#import "_signin.ftl" as si>
<@si.page title="Choose a new password">
    <section class="si-card" aria-labelledby="si-t">
        <h1 id="si-t">Choose a new password</h1>
        <p class="si-sub">for <strong>${(username!)?html}</strong></p>
        <#if error?? && error?has_content><@si.alert text=error/></#if>
        <form action="/sso/dochangepassword/${(token!)?html}" method="post" class="si-form" name="changePasswordForm" data-pwpair data-busy="Saving…">
            <@si.redirectField/>
            <input name="CSRFtoken" type="hidden" value="${(CSRFtoken!)?html}">
            <#-- hidden username so password managers save the new password for the right account -->
            <input type="text" name="__username" value="${(username!)?html}" autocomplete="username" hidden>
            <div class="si-field">
                <label for="user_session_password">New password</label>
                <input id="user_session_password" name="newpassword" type="password" autocomplete="new-password" data-caps aria-describedby="pwHint">
                <div class="si-meter" aria-hidden="true"><i></i></div>
                <p class="si-hint" id="pwHint">At least 12 characters is a good start. Very common passwords are refused.</p>
                <p class="si-caps" hidden>Caps Lock is on.</p>
            </div>
            <div class="si-field">
                <label for="user_session_password_2">Repeat the new password</label>
                <input id="user_session_password_2" name="newpassword" type="password" autocomplete="new-password">
                <p class="si-err" id="pwMatchError" role="alert" hidden>The two passwords don't match.</p>
            </div>
            <button class="si-btn" type="submit">Save new password</button>
        </form>
    </section>
</@si.page>
