<#import "_signin.ftl" as si>
<@si.page title="Forgot your password?">
    <section class="si-card" aria-labelledby="si-t">
        <@si.backToSignIn/>
        <h1 id="si-t">Forgot your password?</h1>
        <p class="si-sub">Enter your username and we'll email you a link to set a new one.</p>
        <#if error?? && error?has_content><@si.alert text=error/></#if>
        <form id="form" method="post" class="si-form" data-busy="Sending…">
            <@si.redirectField/>
            <input name="CSRFtoken" type="hidden" value="${(CSRFtoken!)?html}">
            <div class="si-field">
                <label for="username">Username</label>
                <input id="username" name="username" type="text" required autocomplete="username" autocapitalize="none" autocorrect="off" spellcheck="false" autofocus>
            </div>
            <button id="submitbutton" class="si-btn" name="commit" type="submit" value="Request new password">Email me a link</button>
        </form>
    </section>
</@si.page>
