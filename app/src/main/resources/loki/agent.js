/* Loki Browser agent page library. Injected before every step. Pure DOM, no page globals touched
   except window.__lk. Elements get data-lk="<index>" so actions can find them again. */
if (!window.__lk) window.__lk = (function () {
  var IDX = 'data-lk';
  function vis(e) {
    if (!e || !e.getBoundingClientRect) return false;
    var r = e.getBoundingClientRect();
    if (r.width < 2 || r.height < 2) return false;
    var s = getComputedStyle(e);
    if (s.visibility === 'hidden' || s.display === 'none' || parseFloat(s.opacity) === 0) return false;
    return true;
  }
  function inView(r) { return r.bottom > 0 && r.right > 0 && r.top < innerHeight && r.left < innerWidth; }
  function clean(s) { return (s || '').replace(/\s+/g, ' ').trim(); }
  function label(e) {
    var parts = [e.getAttribute('aria-label'), e.getAttribute('title'), e.getAttribute('placeholder'),
      e.getAttribute('aria-placeholder'), e.getAttribute('data-placeholder'), e.getAttribute('alt')];
    var t = clean(e.innerText || e.textContent || '');
    if (e.tagName === 'INPUT' || e.tagName === 'TEXTAREA' || e.tagName === 'SELECT') t = clean(e.value || '');
    /* a password / OTP / card field's contents never leave the page (not to the model, not to the log) */
    if (secret(e)) t = e.value ? '(filled, hidden)' : '';
    var seen = {}, uniq = parts.filter(function (x) { x = clean(x); if (!x || seen[x.toLowerCase()]) return false; seen[x.toLowerCase()] = 1; return true; });
    var a = clean(uniq.join(' · '));
    return { text: t.slice(0, 80), aria: a.slice(0, 80) };
  }
  /* Password, OTP, PIN and card fields: never typed into, whatever mode. */
  function secret(e) {
    if (!e) return false;
    var t = (e.type || '').toLowerCase();
    if (t === 'password') return true;
    var a = [e.getAttribute('autocomplete'), e.name, e.id, e.getAttribute('placeholder'), e.getAttribute('aria-label'),
      e.getAttribute('inputmode') === 'numeric' && e.maxLength > 0 && e.maxLength <= 8 ? 'otp' : ''].join(' ').toLowerCase();
    return /one-time-code|cc-(number|csc|exp)|\botp\b|passcode|password|passwd|\bpin\b|cvv|cvc|card ?number|cardnumber|security code|upi pin|expiry/.test(a);
  }
  var SEL = 'a[href],button,input:not([type=hidden]),textarea,select,summary,[role=button],[role=link],[role=textbox],' +
    '[role=searchbox],[role=combobox],[role=option],[role=listitem],[role=row],[role=gridcell],[role=tab],[role=menuitem],' +
    '[role=checkbox],[role=radio],[role=switch],[contenteditable=true],[contenteditable=""],[tabindex]:not([tabindex="-1"]),[onclick],span[title]';
  function interactive() {
    var els = [].slice.call(document.querySelectorAll(SEL)).filter(vis);
    // clickable by style too (cursor: pointer) but only small, leaf-ish elements to keep the list short
    [].slice.call(document.querySelectorAll('div,span,img,svg,li')).forEach(function (e) {
      if (els.length > 400) return;
      if (els.indexOf(e) >= 0 || !vis(e)) return;
      if (getComputedStyle(e).cursor === 'pointer' && !(e.parentElement && getComputedStyle(e.parentElement).cursor === 'pointer')) {
        var r = e.getBoundingClientRect(); if (r.width * r.height < 90000) els.push(e);
      }
    });
    return els;
  }
  function role(e) {
    var r = e.getAttribute('role'); if (r) return r;
    var t = e.tagName.toLowerCase();
    if (e.isContentEditable) return 'textbox';
    if (t === 'a') return 'link';
    if (t === 'input') { var ty = (e.type || 'text').toLowerCase(); return ty === 'text' || ty === 'email' ? 'textbox' : ty === 'search' ? 'searchbox' : 'input:' + ty; }
    if (t === 'textarea') return 'textbox';
    return t;
  }
  /* which text box is which: 'search' (a search/filter box) or 'compose' (where a message/post/comment is written) */
  function kindOf(e) {
    var ed = e.isContentEditable || e.tagName === 'INPUT' || e.tagName === 'TEXTAREA';
    if (!ed) return '';
    var a = ((e.getAttribute('aria-label') || '') + ' ' + (e.getAttribute('aria-placeholder') || '') + ' ' + (e.getAttribute('placeholder') || '') + ' ' +
      (e.getAttribute('title') || '') + ' ' + (e.getAttribute('name') || '')).toLowerCase();
    if (/search|filter|find/.test(a) || (e.type || '').toLowerCase() === 'search' || e.getAttribute('role') === 'searchbox' || e.closest('[role=search],#side,form[action*=search]')) return 'search';
    if (/type a message|message|reply|comment|write|compose|caption|post|say something|what's on your mind|chat/.test(a) || e.closest('footer')) return 'compose';
    return '';
  }
  function snap(max) {
    max = max || 150;
    [].slice.call(document.querySelectorAll('[' + IDX + ']')).forEach(function (e) { e.removeAttribute(IDX); });
    var els = interactive(), out = [], n = 0;
    for (var k = 0; k < els.length && out.length < max; k++) {
      var e = els[k], r = e.getBoundingClientRect(), l = label(e);
      if (!l.text && !l.aria && !e.isContentEditable && ['INPUT', 'TEXTAREA', 'SELECT'].indexOf(e.tagName) < 0) continue;
      e.setAttribute(IDX, String(n));
      out.push({ i: n, role: role(e), text: l.text, aria: l.aria, editable: !!(e.isContentEditable || e.tagName === 'INPUT' || e.tagName === 'TEXTAREA'),
        secret: secret(e), kind: kindOf(e), x: Math.round(r.left), y: Math.round(r.top), w: Math.round(r.width), h: Math.round(r.height), inView: inView(r) });
      n++;
    }
    var text = clean((document.body && document.body.innerText) || '').slice(0, 2500);
    return JSON.stringify({ url: location.href, title: document.title, scrollY: Math.round(scrollY), scrollH: document.documentElement.scrollHeight,
      vw: innerWidth, vh: innerHeight, els: out, text: text, focused: document.activeElement ? (document.activeElement.getAttribute(IDX) || '') : '' });
  }
  function el(i) { return document.querySelector('[' + IDX + '="' + i + '"]'); }
  /* where a native tap should land, in WebView pixels */
  function point(e) {
    e.scrollIntoView({ block: 'center', inline: 'center' });
    var r = e.getBoundingClientRect(), vv = window.visualViewport, s = vv ? vv.scale : 1, ox = vv ? vv.offsetLeft : 0, oy = vv ? vv.offsetTop : 0;
    var cx = r.left + r.width / 2, cy = r.top + r.height / 2;
    return { x: Math.round((cx - ox) * s * devicePixelRatio), y: Math.round((cy - oy) * s * devicePixelRatio), cx: cx, cy: cy };
  }
  function fire(e, cx, cy) {
    var o = { bubbles: true, cancelable: true, view: window, clientX: cx, clientY: cy, button: 0, pointerId: 1, pointerType: 'mouse', isPrimary: true };
    ['pointerover', 'pointerenter', 'mouseover', 'pointerdown', 'mousedown'].forEach(function (n) {
      e.dispatchEvent(n.indexOf('pointer') === 0 && window.PointerEvent ? new PointerEvent(n, o) : new MouseEvent(n, o)); });
    if (e.focus) try { e.focus({ preventScroll: true }); } catch (x) { }
    ['pointerup', 'mouseup'].forEach(function (n) {
      e.dispatchEvent(n.indexOf('pointer') === 0 && window.PointerEvent ? new PointerEvent(n, o) : new MouseEvent(n, o)); });
    e.click();
  }
  function click(i) {
    var e = el(i); if (!e) return JSON.stringify({ ok: false, why: 'gone' });
    var p = point(e);
    var target = document.elementFromPoint(p.cx, p.cy) || e;
    if (!e.contains(target) && !target.contains(e)) target = e; // covered by an overlay: click the element itself
    fire(target, p.cx, p.cy);
    return JSON.stringify({ ok: true, x: p.x, y: p.y, label: label(e).text || label(e).aria });
  }
  function valueOf(e) { if (secret(e)) return e.value ? '(hidden)' : ''; return e.isContentEditable ? clean(e.innerText) : (e.value || ''); }
  function selectAll(e) {
    if (e.isContentEditable) { var r = document.createRange(); r.selectNodeContents(e); var s = getSelection(); s.removeAllRanges(); s.addRange(r); }
    else if (e.select) e.select();
  }
  function pick(i) { return i && typeof i === 'object' ? i : el(i); }
  function setValue(e, v) {
    var d = Object.getOwnPropertyDescriptor(Object.getPrototypeOf(e), 'value');
    if (d && d.set) d.set.call(e, v); else e.value = v;
  }
  function put(e, v) {
    try { e.focus({ preventScroll: true }); } catch (x) { }
    setValue(e, v);
    e.dispatchEvent(new Event('input', { bubbles: true }));
    e.dispatchEvent(new Event('change', { bubbles: true }));
    try { e.blur(); } catch (x) { }
  }
  function fieldWords(e) {
    var lab = '';
    if (e.id) { var l = document.querySelector('label[for="' + e.id.replace(/"/g, '') + '"]'); if (l) lab = l.innerText; }
    if (!lab && e.closest('label')) lab = e.closest('label').innerText;
    return [e.getAttribute('autocomplete'), e.name, e.id, e.getAttribute('placeholder'), e.getAttribute('aria-label'), e.type, lab].join(' ').toLowerCase();
  }
  /* Profile autofill for sign-up / login forms: name, email, phone, username. Never passwords, OTPs, cards.
     Only empty, visible fields in this page; returns what was filled. */
  function fillProfile(p) {
    var done = [];
    var ins = [].slice.call(document.querySelectorAll('input,textarea')).filter(function (e) {
      var t = (e.type || 'text').toLowerCase();
      return vis(e) && !e.disabled && !e.readOnly && !secret(e) && ['text', 'email', 'tel', 'search', 'url', ''].indexOf(t) >= 0 && t !== 'search' && !e.value;
    });
    ins.forEach(function (e) {
      var w = fieldWords(e), v = '', k = '';
      if (/search/.test(w)) return;
      if (/given-name|first.?name|fname|\bfirst\b/.test(w)) { v = p.first; k = 'first name'; }
      else if (/family-name|last.?name|lname|surname|\blast\b/.test(w)) { v = p.last; k = 'last name'; }
      else if (/e-?mail/.test(w) || (e.type || '') === 'email') { v = p.email; k = 'email'; }
      else if (/\btel\b|phone|mobile|contact number/.test(w) || (e.type || '') === 'tel') { v = p.phone; k = 'phone'; }
      else if (/user.?name|login|handle|user id|userid/.test(w)) { v = p.username || p.email; k = 'username'; }
      else if (/\bname\b|full.?name|your name/.test(w)) { v = p.name; k = 'name'; }
      if (v && done.indexOf(k) < 0) { put(e, v); done.push(k); }
    });
    return JSON.stringify({ ok: done.length > 0, filled: done });
  }
  /* Saved-login autofill. [dom] is the registrable domain Loki checked in Kotlin; checked again here against the
     real location, so nothing on the page can point it elsewhere. Top document only; https only. */
  function fillLogin(dom, user, pass) {
    var h = location.hostname.toLowerCase();
    if (location.protocol !== 'https:' || !(h === dom || h.slice(-(dom.length + 1)) === '.' + dom)) return JSON.stringify({ ok: false, why: 'domain' });
    var pw = [].slice.call(document.querySelectorAll('input[type=password]')).filter(vis)[0];
    var form = pw ? (pw.form || pw.closest('form') || document) : document;
    var cands = [].slice.call(form.querySelectorAll('input')).filter(function (e) {
      var t = (e.type || 'text').toLowerCase(); return vis(e) && ['text', 'email', 'tel', ''].indexOf(t) >= 0 && !/search/.test(fieldWords(e));
    });
    var u = cands.filter(function (e) { return /user|email|login|phone|mobile|account|id/.test(fieldWords(e)); })[0] || cands[0];
    var r = { ok: false, user: false, pass: false };
    if (u && user) { put(u, user); r.user = true; }
    if (pw && pass) { put(pw, pass); r.pass = true; }
    r.ok = r.user || r.pass;
    return JSON.stringify(r);
  }
  /* caret at the very end of a contenteditable, like a tap after the last letter */
  function caretEnd(e) {
    var r = document.createRange(), n = e;
    while (n.lastChild && n.lastChild.nodeType === 1 && n.lastChild.tagName !== 'BR') n = n.lastChild;
    if (n.lastChild && n.lastChild.nodeType === 3) r.setStart(n.lastChild, n.lastChild.length);
    else r.setStart(n, n.lastChild && n.lastChild.tagName === 'BR' ? n.childNodes.length - 1 : n.childNodes.length);
    r.collapse(true); var s = getSelection(); s.removeAllRanges(); s.addRange(r);
  }
  /* Typing, in small steps the app checks between (editors like Lexical apply input a tick later, so a
     check in the same call sees nothing and a "fallback" would type the text twice or three times).
     prep: click + focus, caret at the end. wipe('select') then wipe('delete'): empty it.
     insert(how): exec = execCommand insertText; beforeinput = a keyboard-like InputEvent (inputs: value
     setter + input event); paste = a synthetic paste carrying a DataTransfer. */
  function prep(i) {
    var e = pick(i); if (!e) return JSON.stringify({ ok: false, why: 'gone' });
    if (secret(e)) return JSON.stringify({ ok: false, why: 'secret' });
    var p = point(e); fire(e, p.cx, p.cy); e.focus();
    if (e.isContentEditable) caretEnd(e); else if (e.setSelectionRange) try { e.setSelectionRange(e.value.length, e.value.length); } catch (x) { }
    var a = document.activeElement;
    return JSON.stringify({ ok: true, x: p.x, y: p.y, value: valueOf(e), focused: a === e || e.contains(a) });
  }
  function wipe(i, phase) {
    var e = pick(i); if (!e) return null;
    if (secret(e)) return null;
    e.focus();
    if (phase === 'select') { selectAll(e); return valueOf(e); }
    if (!valueOf(e)) return '';
    if (e.isContentEditable) {
      e.dispatchEvent(new InputEvent('beforeinput', { inputType: 'deleteContentBackward', bubbles: true, cancelable: true, composed: true }));
      if (valueOf(e)) { selectAll(e); document.execCommand('delete', false, null); }
    } else { setValue(e, ''); e.dispatchEvent(new Event('input', { bubbles: true })); }
    return valueOf(e);
  }
  function insert(i, how, s) {
    var e = pick(i); if (!e) return JSON.stringify({ ok: false, why: 'gone' });
    if (secret(e)) return JSON.stringify({ ok: false, why: 'secret' });
    e.focus();
    if (e.isContentEditable) caretEnd(e);
    var ok = true;
    try {
      if (how === 'exec') ok = document.execCommand('insertText', false, s);
      else if (how === 'beforeinput') {
        if (e.isContentEditable) {
          var go = e.dispatchEvent(new InputEvent('beforeinput', { inputType: 'insertText', data: s, bubbles: true, cancelable: true, composed: true }));
          if (go) e.dispatchEvent(new InputEvent('input', { inputType: 'insertText', data: s, bubbles: true, composed: true }));
        } else {
          setValue(e, (e.value || '') + s);
          e.dispatchEvent(new InputEvent('input', { inputType: 'insertText', data: s, bubbles: true }));
          e.dispatchEvent(new Event('change', { bubbles: true }));
        }
      } else if (how === 'paste') {
        var dt = new DataTransfer(); dt.setData('text/plain', s);
        var g = e.dispatchEvent(new ClipboardEvent('paste', { clipboardData: dt, bubbles: true, cancelable: true, composed: true }));
        if (g && !e.isContentEditable) { setValue(e, (e.value || '') + s); e.dispatchEvent(new Event('input', { bubbles: true })); }
      } else return JSON.stringify({ ok: false, why: 'how' });
    } catch (x) { return JSON.stringify({ ok: false, why: String(x).slice(0, 80) }); }
    return JSON.stringify({ ok: ok });
  }
  /* One-call typing (kept for simple fields). contenteditable: execCommand only, no same-call fallbacks;
     the caller checks a moment later and moves on to the next way if it didn't take. */
  function type(i, s, clear) {
    var e = pick(i); if (!e) return JSON.stringify({ ok: false, why: 'gone' });
    if (secret(e)) return JSON.stringify({ ok: false, why: 'secret' });
    var p = point(e); fire(e, p.cx, p.cy); e.focus();
    if (clear !== false) {
      selectAll(e);
      if (e.isContentEditable) { document.execCommand('delete', false, null); }
      else { setValue(e, ''); e.dispatchEvent(new Event('input', { bubbles: true })); }
    }
    if (e.isContentEditable) {
      var ok = document.execCommand('insertText', false, s);
      if (!ok) e.dispatchEvent(new InputEvent('beforeinput', { inputType: 'insertText', data: s, bubbles: true, cancelable: true }));
    } else {
      setValue(e, (clear === false ? e.value : '') + s);
      e.dispatchEvent(new InputEvent('input', { inputType: 'insertText', data: s, bubbles: true }));
      e.dispatchEvent(new Event('change', { bubbles: true }));
    }
    return JSON.stringify({ ok: valueOf(e).indexOf(clean(s)) >= 0, value: valueOf(e).slice(-200), x: p.x, y: p.y });
  }
  function clear(i) {
    var e = el(i); if (!e) return JSON.stringify({ ok: false, why: 'gone' });
    if (secret(e)) return JSON.stringify({ ok: false, why: 'secret' });
    e.focus(); selectAll(e);
    if (e.isContentEditable) document.execCommand('delete', false, null);
    else { var d = Object.getOwnPropertyDescriptor(Object.getPrototypeOf(e), 'value'); if (d && d.set) d.set.call(e, ''); e.dispatchEvent(new Event('input', { bubbles: true })); }
    return JSON.stringify({ ok: valueOf(e) === '', value: valueOf(e) });
  }
  var KEYS = { Enter: 13, Escape: 27, Tab: 9, Backspace: 8, ArrowDown: 40, ArrowUp: 38, ArrowLeft: 37, ArrowRight: 39, PageDown: 34, PageUp: 33, Space: 32 };
  function key(name) {
    var e = document.activeElement || document.body;
    if (secret(e)) return JSON.stringify({ ok: false, why: 'secret' });
    var code = KEYS[name] || 0, k = name === 'Space' ? ' ' : name;
    var o = { key: k, code: name === 'Space' ? 'Space' : name, keyCode: code, which: code, bubbles: true, cancelable: true };
    var go = e.dispatchEvent(new KeyboardEvent('keydown', o));
    e.dispatchEvent(new KeyboardEvent('keypress', o));
    e.dispatchEvent(new KeyboardEvent('keyup', o));
    if (go && name === 'Enter' && e.form && e.form.requestSubmit && e.tagName === 'INPUT') try { e.form.requestSubmit(); } catch (x) { }
    return JSON.stringify({ ok: true, focused: e.tagName.toLowerCase() });
  }
  function scroll(dir, i) {
    var e = i != null && i !== '' ? el(i) : null, dy = (dir === 'up' ? -1 : 1) * Math.round(innerHeight * 0.8);
    var t = e;
    while (t && t !== document.body && !(t.scrollHeight > t.clientHeight + 20 && /auto|scroll/.test(getComputedStyle(t).overflowY))) t = t.parentElement;
    var before = t && t !== document.body ? t.scrollTop : scrollY;
    if (t && t !== document.body) t.scrollBy(0, dy); else scrollBy(0, dy);
    var after = t && t !== document.body ? t.scrollTop : scrollY;
    return JSON.stringify({ ok: after !== before, moved: after - before });
  }
  function read(i) {
    var e = i != null && i !== '' ? el(i) : document.body;
    if (!e) return JSON.stringify({ ok: false, why: 'gone' });
    var out = [], seen = {}, w = document.createTreeWalker(e, NodeFilter.SHOW_TEXT, null), n;
    while ((n = w.nextNode()) && out.length < 300) {
      var p = n.parentElement; if (!p || !vis(p) || secret(p)) continue;
      var s = clean(n.nodeValue); if (s.length < 1 || seen[s]) continue; seen[s] = 1; out.push(s.slice(0, 200));
    }
    return JSON.stringify({ ok: true, text: out.join('\n').slice(0, 6000) });
  }
  /* Something only he can do on this page: 'qr' (scan / link a device), 'captcha', 'otp', 'login' (a password
     box), or '' when Loki can carry on. Loki never types into these; it pings him instead. */
  function blocker() {
    var t = clean((document.body && document.body.innerText) || '').toLowerCase();
    var any = function (sel) { try { return [].slice.call(document.querySelectorAll(sel)).some(vis); } catch (x) { return false; } };
    if (any('canvas[aria-label*="Scan"],canvas[aria-label*="QR"],[data-ref] canvas') || /scan (the qr code|to log in)|link with phone number|log in with phone number/.test(t)) return 'qr';
    if (any('iframe[src*="recaptcha"],iframe[src*="hcaptcha"],iframe[src*="challenges.cloudflare.com"],iframe[title*="captcha" i],.g-recaptcha,.h-captcha,#captcha,[name="captcha"]') ||
      /verify (that )?you are (a )?human|i'm not a robot|complete the captcha|enter the characters you see/.test(t)) return 'captcha';
    var inputs = [].slice.call(document.querySelectorAll('input,[contenteditable=true]')).filter(vis);
    if (inputs.some(function (e) { var a = [e.getAttribute('autocomplete'), e.name, e.id, e.getAttribute('placeholder'), e.getAttribute('aria-label')].join(' ').toLowerCase();
      return /one-time-code|\botp\b|verification code|passcode/.test(a); })) return 'otp';
    if (inputs.some(function (e) { return (e.type || '').toLowerCase() === 'password'; })) return 'login';
    return '';
  }
  function fingerprint() {
    var a = document.activeElement;
    return location.href + '|' + document.querySelectorAll('*').length + '|' + ((document.body && document.body.innerText) || '').length + '|' + (a ? a.tagName + (a.getAttribute(IDX) || '') : '');
  }
  return { vis: vis, label: label, secret: secret, snap: snap, el: el, point: point, fire: fire, click: click, type: type, clear: clear,
    key: key, fillProfile: fillProfile, fillLogin: fillLogin, scroll: scroll, read: read, fp: fingerprint, prep: prep, wipe: wipe, insert: insert, blocker: blocker,
    value: function (i) { var e = pick(i); return e ? valueOf(e) : null; } };
})();
