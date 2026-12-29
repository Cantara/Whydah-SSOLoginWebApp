<!DOCTYPE HTML>
<html lang="en">
<head>
	<title>Link expired - Whydah</title>
    <meta http-equiv="Content-Type" content="text/html; charset=utf-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1"/>
    <link rel="stylesheet" href="/sso/css/whydah.css" TYPE="text/css"/>
     <link rel="icon" href="/sso/images/favicon.ico" type="image/x-icon"/>
    <style>a.button{display:block;box-sizing:border-box;text-align:center;text-decoration:none;padding:.6em}.login-box p{margin:.8em 0}</style>
</head>
<body>
<div id="page-content">
    <div id="login-page">
        <div id="logo">
            <img src="${logoURL}" alt="Whydah"/>
            <h2>This link has expired</h2>
        </div>
        <div class="login-box">
            <p>The link to set a new password is no longer valid. It may be too old, already used, or not copied in full.</p>
            <#if redirectURI??>
              <p><a class="button button-login" href="/sso/resetpassword?redirectURI=${redirectURI?url}">Send me a new link</a></p>
            <#else>
              <p><a class="button button-login" href="/sso/resetpassword">Send me a new link</a></p>
            </#if>
            <p><a href="/sso/login">Back to sign in</a></p>
        </div>
    </div>
</div>
</body>
</html>
