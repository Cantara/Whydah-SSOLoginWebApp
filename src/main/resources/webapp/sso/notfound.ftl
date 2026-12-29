<#import "_signin.ftl" as si>
<@si.page title="Page not found">
    <@si.message kind="info" icon="search" heading="Page not found"
        text="There is no page at this address. It may have been mistyped or moved.">
        <a class="si-btn" href="/sso/login">Go to sign in</a>
    </@si.message>
</@si.page>
