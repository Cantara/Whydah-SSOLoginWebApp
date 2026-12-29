<#import "_signin.ftl" as si>
<@si.page title="Link expired">
    <@si.message kind="warn" icon="clock" heading="This link has expired"
        text="The link to set a new password is no longer valid. It may be too old, already used, or not copied in full.">
        <a class="si-btn" href="/sso/resetpassword<#if redirectURI?? && redirectURI?has_content>?redirectURI=${redirectURI?url('UTF-8')}</#if>">Send me a new link</a>
        <@si.backToSignIn/>
    </@si.message>
</@si.page>
