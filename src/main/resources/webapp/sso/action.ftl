<!DOCTYPE html>
<html>
<head>
    <title>Whydah Redirection</title>
    <meta http-equiv="refresh" content="0;url=${redirect!"/sso/welcome"}">
    <meta charset="utf-8"/>
    <meta name="viewport" content="width=device-width, initial-scale=1"/>
    <link rel="stylesheet" href="/sso/css/whydah.css" type="text/css"/>
    <link rel="shortcut icon" href="/sso/images/favicon.ico" type="image/x-icon"/>
    <link rel="icon" href="/sso/images/favicon.ico" type="image/x-icon"/>
</head>
<body>
    <div id="page-content">
        <#if SessionCheck??]
            <#if SessionCheck == true>
            </#if>
        <#else>
            <div id="logo">
                <img src="/sso/images/single-dot.gif" alt="Site logo"/>
                <#-- Never print the address: it can carry the one-time sign-in ticket, and on a phone it ran off the screen. -->
                <h2>One moment&hellip;</h2>
                <p><a href="${(redirect!"/sso/welcome")?html}">Continue</a></p>
            </div>
        </#if>
    </div>
</body>
</html>
