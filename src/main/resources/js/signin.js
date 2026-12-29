/* Behaviour for the sign-in pages. No dependencies; the pages work without it.
   - form[data-busy]: the button shows "Signing in…" (or the given text) and a second press is ignored.
   - input[data-caps]: shows the next .si-caps element while Caps Lock is on.
   - form[data-pwpair]: new password + repeat: strength bar, match check before sending. */
(function () {
    function each(sel, fn) { var l = document.querySelectorAll(sel); for (var i = 0; i < l.length; i++) fn(l[i]); }

    each('form[data-busy]', function (form) {
        var sent = false;
        form.addEventListener('submit', function (e) {
            if (e.defaultPrevented) return;
            if (sent) { e.preventDefault(); return; }
            sent = true;
            var b = form.querySelector('[data-busy-button]') || form.querySelector('button[type=submit],input[type=submit]');
            if (!b) return;
            b.setAttribute('aria-busy', 'true');
            // change only what is shown: the button's name/value are still sent with the form
            if (b.tagName === 'BUTTON') b.innerHTML = '<span class="si-spin" aria-hidden="true"></span>' + form.getAttribute('data-busy');
            // a page restored from the back/forward cache must be usable again
            window.addEventListener('pageshow', function (ev) { if (ev.persisted) { sent = false; b.removeAttribute('aria-busy'); } });
        });
    });

    each('input[data-caps]', function (input) {
        var note = input.closest('.si-field') && input.closest('.si-field').querySelector('.si-caps');
        if (!note) return;
        function check(e) { if (e.getModifierState) note.hidden = !e.getModifierState('CapsLock'); }
        input.addEventListener('keydown', check);
        input.addEventListener('keyup', check);
        input.addEventListener('blur', function () { note.hidden = true; });
    });

    each('form[data-pwpair]', function (form) {
        var a = form.querySelector('#user_session_password'), b = form.querySelector('#user_session_password_2');
        var bar = form.querySelector('.si-meter i'), hint = form.querySelector('#pwHint'), err = form.querySelector('#pwMatchError');
        if (!a || !b) return;
        var base = hint ? hint.textContent : '';
        var COLORS = ['#c0392b', '#c0392b', '#d68910', '#1d857b', '#1d857b'];
        var WORDS = ['Too short', 'Too short', 'Okay. Longer is stronger', 'Strong', 'Very strong'];
        function score(v) { return Math.min(4, (v.length >= 8) + (v.length >= 12) + (/[^A-Za-z]/.test(v)) + (v.length >= 16)); }
        function update() {
            var v = a.value, s = score(v);
            if (bar) { bar.style.width = v ? (25 * Math.max(1, s)) + '%' : '0'; bar.style.background = COLORS[s]; }
            if (hint) hint.textContent = v ? WORDS[s] : base;
            if (err && (!b.value || b.value === v)) err.hidden = true;
        }
        a.addEventListener('input', update);
        b.addEventListener('input', update);
        b.addEventListener('blur', function () { if (err && b.value && b.value !== a.value) { err.textContent = 'The two passwords don\u2019t match.'; err.hidden = false; } });
        form.addEventListener('submit', function (e) {
            var msg = !a.value ? 'Enter a new password.' : (a.value !== b.value ? 'The two passwords don\u2019t match.' : '');
            if (msg) { e.preventDefault(); if (err) { err.textContent = msg; err.hidden = false; } (a.value ? b : a).focus(); }
        }, true);
    });
})();
