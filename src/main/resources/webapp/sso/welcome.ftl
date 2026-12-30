<#-- Whydah SSO portal: the apps the signed-in person has roles in (from their user token), and their account.
     Same layout as the Elprint portal. Apps tagged HIDDEN are not listed. When appadmin.url is set, apps the
     person administers (UserAdmin role, or every app for a Whydah superadmin) get a "Manage people" link to
     Whydah-AppAdminWebApp. Nothing from the token is inserted as HTML. -->
<!DOCTYPE html>
<html lang="en">
<head>
    <meta charset="utf-8"/>
    <meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover"/>
    <title>Whydah · Your apps</title>
    <link href="https://fonts.googleapis.com/css2?family=Roboto:wght@400;500;600&display=swap" rel="stylesheet">
    <link rel="stylesheet" href="css/portal.css?v=1"/>
    <link rel="icon" href="images/favicon.ico" type="image/x-icon"/>
</head>
<body>
<header class="topbar">
    <div class="topbar-inner">
        <img class="logo" src="${(logoURL!"images/whydah-logo-wide.png")?html}" alt="Whydah"/>
        <nav class="tabs-nav" aria-label="Sections">
            <a class="nav-item" href="#apps" data-view="apps">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" aria-hidden="true"><rect x="3.5" y="3.5" width="7" height="7" rx="1.5"/><rect x="13.5" y="3.5" width="7" height="7" rx="1.5"/><rect x="3.5" y="13.5" width="7" height="7" rx="1.5"/><rect x="13.5" y="13.5" width="7" height="7" rx="1.5"/></svg>
                <span>Apps</span></a>
            <a class="nav-item" href="#account" data-view="account">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" aria-hidden="true"><circle cx="12" cy="8.5" r="3.8"/><path d="M4.5 20.5c1.2-3.6 4.1-5.5 7.5-5.5s6.3 1.9 7.5 5.5" stroke-linecap="round"/></svg>
                <span>Account</span></a>
        </nav>
        <div class="who">
            <span class="name">Signed in as <strong id="who-name">${(realname!"")?html}</strong></span>
            <a class="btn btn-ghost" href="logout">Sign out</a>
        </div>
    </div>
</header>

<main class="portal">
  <section data-panel="apps">
    <h1 id="greeting">Welcome</h1>
    <p class="lead">Your apps. You only see the ones you have access to.</p>
    <div class="apps" id="apps"></div>
    <div class="empty" id="no-apps" hidden>You don't have access to any apps yet. Ask the people who run the app you need to give your account access.</div>
  </section>

  <section data-panel="account" hidden>
    <section class="acct-card" aria-labelledby="me-name">
        <div class="me-head">
            <div class="me-avatar" id="me-avatar" aria-hidden="true"></div>
            <div class="me-id">
                <h1 id="me-name">${(realname!"Your account")?html}</h1>
                <div class="me-sub" id="me-sub"></div>
            </div>
        </div>
        <dl class="details" id="profile"></dl>
    </section>

    <#if (passkeysOn!false) == true>
    <#-- shown by passkey.js only in a browser that supports passkeys -->
    <section class="acct-card" id="pk-card" hidden data-csrf="${(CSRFtoken!)?html}" aria-labelledby="pk-title">
        <h2 id="pk-title">Passkeys</h2>
        <p>Sign in with your face, fingerprint or device PIN instead of your password. The passkey stays on your phone or computer; this sign-in keeps only its public part.</p>
        <ul class="pk-list" id="pk-list"></ul>
        <p class="pk-none" id="pk-none">You have no passkeys yet.</p>
        <p class="pk-msg" id="pk-msg" role="status" hidden></p>
        <div class="acct-actions"><button class="btn btn-primary" id="pk-add" type="button" hidden>Add a passkey</button></div>
    </section>
    </#if>

    <section class="acct-card" aria-labelledby="session-title">
        <h2 id="session-title">This session</h2>
        <p>Signing out ends your session in every app that uses this sign-in.</p>
        <dl class="details" id="session"></dl>
        <div class="acct-actions">
            <a class="btn btn-ghost" href="resetpassword">Reset password</a>
            <a class="btn btn-ghost" href="logout">Sign out everywhere</a>
        </div>
    </section>
  </section>
</main>
<footer class="page-foot">Whydah SSO<#if version?? && version?has_content> · ${version?html}</#if></footer>

<script type="application/json" id="app-links">${(appLinks!"[]")?replace("</", "<\\/")}</script>
<script>
(function () {
    var tokenXml = '${(usertoken!"")?js_string}';
    var appAdmin = '${(appAdminUrl!"")?js_string}';
    var session = { level: '${(securitylevel!"")?js_string}', defcon: '${(defcon!"")?js_string}' };
    var links = [];
    try { links = JSON.parse(document.getElementById('app-links').textContent || '[]'); } catch (e) { links = []; }
    if (!Array.isArray(links)) links = [];
    var doc = tokenXml ? new DOMParser().parseFromString(tokenXml, 'application/xml') : null;
    var root = doc && doc.documentElement && doc.documentElement.nodeName !== 'parsererror' ? doc.documentElement : null;
    function text(el, tag) { var n = el && el.getElementsByTagName(tag)[0]; return n ? n.textContent.trim() : ''; }
    function el(tag, cls, txt) { var e = document.createElement(tag); if (cls) e.className = cls; if (txt != null) e.textContent = txt; return e; }

    // ---------- who ----------
    var first = text(root, 'firstname'), last = text(root, 'lastname'), username = text(root, 'username'), email = text(root, 'email');
    var full = (first + ' ' + last).trim();
    if (first) document.getElementById('greeting').textContent = 'Welcome, ' + first;
    if (full) { document.getElementById('who-name').textContent = full; document.getElementById('me-name').textContent = full; }
    document.getElementById('me-sub').textContent = [username, email].filter(Boolean).join(' · ');
    var initials = ((first.charAt(0) || '') + (last.charAt(0) || '')) || username.charAt(0) || '?';
    document.getElementById('me-avatar').textContent = initials.toUpperCase();

    function rows(dl, list) {
        list.forEach(function (p) {
            if (!p[1] || p[1] === '0' && !p[3]) return;
            var dd = el('dd'), v = el('span', p[2] ? 'ref' : null, p[1]); dd.appendChild(v);
            if (p[2]) {
                var cp = el('button', 'copy', 'Copy'); cp.type = 'button'; cp.setAttribute('aria-label', 'Copy ' + p[0].toLowerCase());
                cp.addEventListener('click', function () {
                    var shown = function (t) { cp.textContent = t; setTimeout(function () { cp.textContent = 'Copy'; }, 1500); };
                    if (navigator.clipboard) navigator.clipboard.writeText(p[1]).then(function () { shown('Copied'); }, function () { shown('Select it'); });
                    else shown('Select it');
                });
                dd.appendChild(cp);
            }
            dl.appendChild(el('dt', null, p[0])); dl.appendChild(dd);
        });
        dl.hidden = !dl.children.length;
    }
    rows(document.getElementById('profile'), [
        ['Email', email],
        ['Phone', text(root, 'cellphone')],
        ['Person reference', text(root, 'personRef') || text(root, 'personref'), true]
    ]);
    rows(document.getElementById('session'), [
        ['Security level', session.level || text(root, 'securitylevel'), false, true],
        ['Threat level', session.defcon || text(root, 'DEFCON')]
    ]);

    // ---------- apps: the person's role entries, grouped by application id ----------
    var byApp = {}, order = [], superadmin = false;
    if (root) Array.prototype.forEach.call(root.getElementsByTagName('application'), function (a) {
        var id = a.getAttribute('ID') || text(a, 'applicationId');
        if (!id) return;
        var e = byApp[id];
        if (!e) { e = byApp[id] = { id: id, name: text(a, 'applicationName'), roles: [], orgs: [] }; order.push(id); }
        var org = text(a, 'organizationName');
        if (org && org !== 'Whydah' && e.orgs.indexOf(org) === -1) e.orgs.push(org);   // the default organisation says nothing
        Array.prototype.forEach.call(a.getElementsByTagName('role'), function (r) {
            var n = (r.getAttribute('name') || '').trim(), v = (r.getAttribute('value') || '').trim();
            // Internal markers, not access: PW_SET ("password has been set", from UAS) and
            // OpenIDConnect (the scopes the person accepted for an OAuth2 client, stored by OAuth2Service).
            if (!n || n === 'PW_SET' || n === 'OpenIDConnect') return;
            if (n === 'UserAdmin') { e.admin = true; return; }   // admin of the app's people, shown as the Manage people link
            if (id === '2219' && n === 'WhydahUserAdmin') superadmin = true;
            var label = (!v || /^(true|1|yes)$/i.test(v) || v === n) ? n : n + ': ' + v;
            if (e.roles.indexOf(label) === -1) e.roles.push(label);
        });
    });
    function linkFor(id, name) {
        for (var i = 0; i < links.length; i++) { var l = links[i]; if (String(l.id) === String(id) || (name && l.name === name)) return l; }
        return null;
    }
    function safeUrl(u) { return /^https?:\/\/[^\s"'<>]+$/i.test(u || '') ? u : null; }

    var grid = document.getElementById('apps'), shown = 0;
    order.forEach(function (id) {
        var e = byApp[id], l = linkFor(id, e.name);
        if (!e.roles.length && !e.admin && !superadmin) return;   // only internal markers on this app
        if (l && l.tags && String(l.tags).indexOf('HIDDEN') !== -1) return;
        var name = e.name || (l && l.name) || ('App ' + id), url = safeUrl(l && l.applicationUrl);
        var card = el('div', 'app-card' + (url ? ' linked' : ''));
        if (url) {
            var main = el('a', 'app-main'); main.href = url; main.target = '_blank'; main.rel = 'noopener';
            main.setAttribute('aria-label', 'Open ' + name + ' (opens in a new tab)');
            card.appendChild(main);
        }
        card.appendChild(el('div', 'app-icon', name.replace(/^Whydah-/, '').charAt(0).toUpperCase() || '?'));
        card.appendChild(el('div', 'app-name', name));
        if (url) card.appendChild(el('div', 'app-host', url.replace(/^https?:\/\//, '').replace(/\/$/, '')));
        var chips = el('div', 'chips');
        e.roles.forEach(function (r) { chips.appendChild(el('span', 'chip', r)); });
        e.orgs.forEach(function (o) { chips.appendChild(el('span', 'chip org', o)); });
        if (chips.children.length) card.appendChild(chips);
        var foot = el('div', 'app-foot');
        if (appAdmin && (e.admin || superadmin)) {
            var m = el('a', 'app-manage', 'Manage people');
            m.href = appAdmin.replace(/\/?$/, '/') + '?app=' + encodeURIComponent(id);
            m.setAttribute('aria-label', 'Manage the people of ' + name);
            foot.appendChild(m);
        }
        foot.appendChild(el('div', url ? 'app-open' : 'app-open none', url ? 'Open ↗' : 'No web address'));
        card.appendChild(foot);
        grid.appendChild(card); shown++;
    });
    if (!shown) { grid.hidden = true; document.getElementById('no-apps').hidden = false; }

    // ---------- views ----------
    var panels = document.querySelectorAll('[data-panel]'), items = document.querySelectorAll('.nav-item');
    function show() {
        var v = (location.hash || '#apps').slice(1);
        if (v !== 'apps' && v !== 'account') v = 'apps';
        Array.prototype.forEach.call(panels, function (p) { p.hidden = p.getAttribute('data-panel') !== v; });
        Array.prototype.forEach.call(items, function (a) {
            var on = a.getAttribute('data-view') === v;
            a.classList.toggle('active', on);
            if (on) a.setAttribute('aria-current', 'page'); else a.removeAttribute('aria-current');
        });
    }
    window.addEventListener('hashchange', show);
    show();
})();
</script>
<script src="/sso/js/passkey.js?v=1"></script>
</body>
</html>
