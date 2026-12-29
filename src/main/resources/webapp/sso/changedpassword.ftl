<#import "_signin.ftl" as si>
<@si.page title="Password changed">
    <@si.message kind="ok" icon="ok" heading="Password changed"
        text="The password for <strong>${(username!)?html}</strong> is changed. Use it next time you sign in.">
        <a class="si-btn" href="/sso/welcome">Continue</a>
    </@si.message>
</@si.page>
