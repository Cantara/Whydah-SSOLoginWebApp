/* Passkeys (WebAuthn) for the Whydah sign-in pages. No dependencies.
   - #pk-login (sign-in page): "Sign in with a passkey". On success the SSO cookie is set and the page goes to
     /sso/login with the same redirectURI, so the normal hand-over to the app runs unchanged.
   - #pk-card (account page): the person's passkeys, with Add and Remove.
   Both stay hidden in a browser without passkey support. Every call sends the page's CSRF token; when the
   token has expired (3 minutes) a fresh one is fetched once and the call repeated. */
(function () {
    // the after-sign-in offer must never strand anyone: without passkey support, go straight on
    var offerEl = document.getElementById('pk-offer');
    if (!window.PublicKeyCredential || !navigator.credentials) {
        if (offerEl) location.replace(offerEl.getAttribute('data-continue') || '/sso/login');
        return;
    }
    var BASE = '/sso/passkey/';

    // ---------- base64url <-> bytes, and the JSON shapes the server speaks ----------
    function dec(s) {
        s = s.replace(/-/g, '+').replace(/_/g, '/'); while (s.length % 4) s += '=';
        var b = atob(s), a = new Uint8Array(b.length); for (var i = 0; i < b.length; i++) a[i] = b.charCodeAt(i); return a.buffer;
    }
    function enc(buf) {
        if (!buf) return null;
        var a = new Uint8Array(buf), s = ''; for (var i = 0; i < a.length; i++) s += String.fromCharCode(a[i]);
        return btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
    }
    function ids(list) { return (list || []).map(function (c) { var o = {}; for (var k in c) o[k] = c[k]; o.id = dec(c.id); return o; }); }
    function creationOptions(o) {
        var p = o.publicKey, out = {}; for (var k in p) out[k] = p[k];
        out.challenge = dec(p.challenge);
        out.user = { id: dec(p.user.id), name: p.user.name, displayName: p.user.displayName };
        if (p.excludeCredentials) out.excludeCredentials = ids(p.excludeCredentials);
        return { publicKey: out };
    }
    function requestOptions(o) {
        var p = o.publicKey, out = {}; for (var k in p) out[k] = p[k];
        out.challenge = dec(p.challenge);
        if (p.allowCredentials) out.allowCredentials = ids(p.allowCredentials);
        return { publicKey: out };
    }
    function credentialJson(c) {
        var r = c.response, resp = { clientDataJSON: enc(r.clientDataJSON) };
        if (r.attestationObject) {
            resp.attestationObject = enc(r.attestationObject);
            if (r.getTransports) try { resp.transports = r.getTransports(); } catch (e) { /* older browsers */ }
        } else {
            resp.authenticatorData = enc(r.authenticatorData);
            resp.signature = enc(r.signature);
            if (r.userHandle) resp.userHandle = enc(r.userHandle);
        }
        return JSON.stringify({ type: c.type, id: c.id, rawId: enc(c.rawId), response: resp,
            clientExtensionResults: c.getClientExtensionResults ? c.getClientExtensionResults() : {} });
    }

    // ---------- calls ----------
    function post(token, path, params, retried) {
        var body = new URLSearchParams(params || {}); body.set('CSRFtoken', token.value);
        return fetch(BASE + path, { method: 'POST', credentials: 'same-origin', body: body,
            headers: { 'Accept': 'application/json' } }).then(function (r) {
            return r.json().catch(function () { return {}; }).then(function (j) {
                if (r.status === 403 && !retried && /expired/i.test(j.error || '')) {
                    return fetch(BASE + 'token', { credentials: 'same-origin' }).then(function (t) { return t.json(); })
                        .then(function (t) { token.value = t.csrf; return post(token, path, params, true); });
                }
                if (!r.ok) throw new Error(j.error || 'Something went wrong. Please try again.');
                return j;
            });
        });
    }
    function cancelled(e) { return e && (e.name === 'NotAllowedError' || e.name === 'AbortError'); }
    function show(el, text) { if (!el) return; el.querySelector('span').textContent = text; el.hidden = !text; }

    // ---------- sign in ----------
    var login = document.getElementById('pk-login');
    if (login) {
        var token = { value: login.getAttribute('data-csrf') }, err = document.getElementById('pk-error');
        login.hidden = false;
        var label = login.innerHTML;
        login.addEventListener('click', function () {
            if (login.getAttribute('aria-busy') === 'true') return;
            show(err, '');
            login.setAttribute('aria-busy', 'true');
            login.innerHTML = '<span class="si-spin" aria-hidden="true"></span>Waiting for your passkey…';
            function done() { login.removeAttribute('aria-busy'); login.innerHTML = label; }
            post(token, 'login/start').then(function (s) {
                return navigator.credentials.get(requestOptions(s.options)).then(function (c) {
                    return post(token, 'login/finish', { ceremony: s.ceremony, credential: credentialJson(c) });
                });
            }).then(function () {
                var r = login.getAttribute('data-redirect') || 'welcome';
                location.href = '/sso/login?redirectURI=' + encodeURIComponent(r);
            }).catch(function (e) {
                done();
                show(err, cancelled(e) ? 'Passkey sign-in was cancelled. You can try again or use your password.' : e.message);
            });
        });
    }

    // ---------- after sign-in: "Sign in faster next time?" ----------
    if (offerEl) {
        var next = offerEl.getAttribute('data-continue') || '/sso/login', otok = { value: offerEl.getAttribute('data-csrf') },
            oadd = document.getElementById('pk-offer-add'), olater = document.getElementById('pk-offer-later'),
            oerr = document.getElementById('pk-offer-error'), ook = document.getElementById('pk-offer-ok');
        function go() { location.replace(next); }
        // only offer it on a device that can make a passkey itself (Face ID, fingerprint, Windows Hello, screen lock)
        var can = PublicKeyCredential.isUserVerifyingPlatformAuthenticatorAvailable
            ? PublicKeyCredential.isUserVerifyingPlatformAuthenticatorAvailable() : Promise.resolve(false);
        can.then(function (yes) { if (!yes) go(); }, go);
        olater.addEventListener('click', function () {
            if (olater.getAttribute('data-done') === '1') return;   // after an add or a failure it just continues
            document.cookie = 'whydah_passkey_later=1; Max-Age=' + 30 * 24 * 3600 + '; Path=/sso; SameSite=Lax' + (location.protocol === 'https:' ? '; Secure' : '');
        });
        oadd.addEventListener('click', function () {
            if (oadd.getAttribute('aria-busy') === 'true') return;
            show(oerr, ''); oadd.setAttribute('aria-busy', 'true');
            var label = oadd.innerHTML;
            oadd.innerHTML = '<span class="si-spin" aria-hidden="true"></span>Waiting for your device…';
            post(otok, 'register/start').then(function (s) {
                return navigator.credentials.create(creationOptions(s.options)).then(function (c) {
                    return post(otok, 'register/finish', { ceremony: s.ceremony, credential: credentialJson(c) });
                });
            }).then(function (j) {
                oadd.hidden = true; olater.hidden = true;
                ook.textContent = 'Passkey added on ' + (j.device || 'this device') + '. Next time, choose \u201cSign in with a passkey\u201d. Taking you on…';
                ook.hidden = false;
                setTimeout(go, 1800);
            }).catch(function (e) {
                oadd.removeAttribute('aria-busy'); oadd.innerHTML = label;
                olater.textContent = 'Continue'; olater.setAttribute('data-done', '1');
                show(oerr, cancelled(e) ? 'No passkey was added. You can add one later under Account.'
                    : e.name === 'InvalidStateError' ? 'This device already has a passkey for your account.' : e.message);
            });
        });
    }

    // ---------- the account page: your passkeys ----------
    var card = document.getElementById('pk-card');
    if (card) {
        var tok = { value: card.getAttribute('data-csrf') }, list = document.getElementById('pk-list'),
            add = document.getElementById('pk-add'), msg = document.getElementById('pk-msg'), none = document.getElementById('pk-none');
        function note(text, bad) { msg.textContent = text || ''; msg.className = 'pk-msg' + (bad ? ' bad' : ''); msg.hidden = !text; }
        function when(iso) { try { return new Date(iso).toLocaleDateString(undefined, { year: 'numeric', month: 'short', day: 'numeric' }); } catch (e) { return iso; } }
        function el(t, c, x) { var e = document.createElement(t); if (c) e.className = c; if (x != null) e.textContent = x; return e; }
        function render(j) {
            list.textContent = '';
            (j.passkeys || []).forEach(function (p) {
                var li = el('li', 'pk-item'), info = el('div', 'pk-info');
                info.appendChild(el('div', 'pk-dev', p.device || 'Passkey'));
                info.appendChild(el('div', 'pk-when', 'Added ' + when(p.created) + (p.lastUsed ? ' · last used ' + when(p.lastUsed) : ' · not used yet')));
                var rm = el('button', 'btn btn-ghost pk-rm', 'Remove'); rm.type = 'button';
                rm.setAttribute('aria-label', 'Remove the passkey on ' + (p.device || 'this device'));
                rm.addEventListener('click', function () {
                    if (rm.getAttribute('data-sure') !== '1') {
                        rm.setAttribute('data-sure', '1'); rm.textContent = 'Tap again to remove';
                        setTimeout(function () { rm.removeAttribute('data-sure'); rm.textContent = 'Remove'; }, 4000);
                        return;
                    }
                    rm.disabled = true;
                    post(tok, 'remove', { id: p.id }).then(function () { note('Passkey removed. Also delete it from the device\u2019s password manager.'); load(); })
                        .catch(function (e) { rm.disabled = false; note(e.message, true); });
                });
                li.appendChild(info); li.appendChild(rm); list.appendChild(li);
            });
            none.hidden = !!(j.passkeys && j.passkeys.length);
            add.hidden = !j.canAdd;
            if (!j.canAdd) none.textContent = 'Passkeys are not available for this account. Administrator accounts always sign in with a password.';
        }
        function load() { return post(tok, 'list').then(render).catch(function (e) { note(e.message, true); }); }
        add.addEventListener('click', function () {
            add.disabled = true; note('');
            post(tok, 'register/start').then(function (s) {
                return navigator.credentials.create(creationOptions(s.options)).then(function (c) {
                    return post(tok, 'register/finish', { ceremony: s.ceremony, credential: credentialJson(c) });
                });
            }).then(function (j) { note('Passkey added on ' + (j.device || 'this device') + '. Next time you can sign in with it.'); return load(); })
              .catch(function (e) {
                  note(cancelled(e) ? 'No passkey was added.' : e.name === 'InvalidStateError'
                      ? 'This device already has a passkey for your account.' : e.message, !cancelled(e));
              })
              .then(function () { add.disabled = false; });
        });
        card.hidden = false;
        load();
    }
})();
