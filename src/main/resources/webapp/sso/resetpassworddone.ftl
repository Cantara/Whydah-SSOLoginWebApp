<#import "_signin.ftl" as si>
<@si.page title="Check your email">
    <@si.message kind="info" icon="mail" heading="Check your email"
        text="We've sent a link to set a new password to the email address for <strong>${(username!)?html}</strong>. Your current password keeps working until you set a new one.">
        <a class="si-btn alt" href="/sso/resetpassword<#if redirectURI?? && redirectURI?has_content>?redirectURI=${redirectURI?url('UTF-8')}</#if>">I didn't get it. Try again</a>
        <@si.backToSignIn/>
    </@si.message>
</@si.page>
