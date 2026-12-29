<#import "_signin.ftl" as si>
<@si.page title="Check your email">
    <#if error?? && error?has_content>
    <section class="si-card" aria-labelledby="si-t">
        <@si.backToSignIn/>
        <h1 id="si-t">We couldn't create your account</h1>
        <@si.alert text=error/>
        <div class="si-stack"><a class="si-btn" href="/sso/signup<#if redirectURI?? && redirectURI?has_content>?redirectURI=${redirectURI?url('UTF-8')}</#if>">Try again</a></div>
    </section>
    <#else>
    <@si.message kind="info" icon="mail" heading="Check your email"
        text="We've sent a link to the email address you gave for <strong>${(username!)?html}</strong>. Open it to choose your password and finish signing up.">
        <@si.backToSignIn/>
    </@si.message>
    </#if>
</@si.page>
