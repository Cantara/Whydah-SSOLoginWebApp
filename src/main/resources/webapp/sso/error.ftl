<#import "_signin.ftl" as si>
<@si.page title="Something went wrong">
    <#if errorMessage?? && (errorMessage?trim)?has_content>
        <#assign msg = errorMessage?trim?html>
    <#else>
        <#assign msg = "The service is having a temporary problem. It usually takes only a few minutes.">
    </#if>
    <@si.message kind="warn" icon="warn" heading="Something went wrong" text=msg>
        <a class="si-btn" href="javascript:location.reload();">Try again</a>
        <@si.backToSignIn label="Go to sign in"/>
    </@si.message>
</@si.page>
