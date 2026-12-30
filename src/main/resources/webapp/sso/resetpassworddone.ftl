<#import "_signin.ftl" as si>
<@si.page title="Check your email">
    <@si.message kind="info" icon="mail" heading="Check your email"
        text="If there is an account called <strong>${(username!)?html}</strong>, we've sent a link to set a new password to its email address. It can take a few minutes. Your current password keeps working until you set a new one.">
        <a class="si-btn alt" href="/sso/resetpassword<#if redirectURI?? && redirectURI?has_content>?redirectURI=${redirectURI?url('UTF-8')}</#if>">I didn't get it. Try again</a>
        <@si.backToSignIn/>
    </@si.message>
</@si.page>
