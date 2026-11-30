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
  function snap(max) {
    max = max || 150;
    [].slice.call(document.querySelectorAll('[' + IDX + ']')).forEach(function (e) { e.removeAttribute(IDX); });
    var els = interactive(), out = [], n = 0;
    for (var k = 0; k < els.length && out.length < max; k++) {
      var e = els[k], r = e.getBoundingClientRect(), l = label(e);
      if (!l.text && !l.aria && !e.isContentEditable && ['INPUT', 'TEXTAREA', 'SELECT'].indexOf(e.tagName) < 0) continue;
      e.setAttribute(IDX, String(n));
      out.push({ i: n, role: role(e), text: l.text, aria: l.aria, editable: !!(e.isContentEditable || e.tagName === 'INPUT' || e.tagName === 'TEXTAREA'),
        secret: secret(e), x: Math.round(r.left), y: Math.round(r.top), w: Math.round(r.width), h: Math.round(r.height), inView: inView(r) });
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
  function valueOf(e) { return e.isContentEditable ? clean(e.innerText) : (e.value || ''); }
  function selectAll(e) {
    if (e.isContentEditable) { var r = document.createRange(); r.selectNodeContents(e); var s = getSelection(); s.removeAllRanges(); s.addRange(r); }
    else if (e.select) e.select();
  }
  /* Real typing. contenteditable editors (WhatsApp's Lexical, Draft, ProseMirror) ignore value sets,
     so text goes in through execCommand('insertText') / beforeinput like a keyboard would. */
  function type(i, s, clear) {
    var e = typeof i === 'object' ? i : el(i); if (!e) return JSON.stringify({ ok: false, why: 'gone' });
    if (secret(e)) return JSON.stringify({ ok: false, why: 'secret' });
    var p = point(e); fire(e, p.cx, p.cy); e.focus();
    if (clear !== false) {
      selectAll(e);
      if (e.isContentEditable) { document.execCommand('delete', false, null); }
      else { var d0 = Object.getOwnPropertyDescriptor(Object.getPrototypeOf(e), 'value'); if (d0 && d0.set) d0.set.call(e, ''); e.dispatchEvent(new Event('input', { bubbles: true })); }
    }
    if (e.isContentEditable) {
      var ok = document.execCommand('insertText', false, s);
      if (!ok || valueOf(e).indexOf(clean(s)) < 0) {
        e.dispatchEvent(new InputEvent('beforeinput', { inputType: 'insertText', data: s, bubbles: true, cancelable: true }));
        if (valueOf(e).indexOf(clean(s)) < 0) e.dispatchEvent(new InputEvent('input', { inputType: 'insertText', data: s, bubbles: true }));
      }
    } else {
      var d = Object.getOwnPropertyDescriptor(Object.getPrototypeOf(e), 'value');
      var v = (clear === false ? e.value : '') + s;
      if (d && d.set) d.set.call(e, v); else e.value = v;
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
  function fingerprint() {
    var a = document.activeElement;
    return location.href + '|' + document.querySelectorAll('*').length + '|' + ((document.body && document.body.innerText) || '').length + '|' + (a ? a.tagName + (a.getAttribute(IDX) || '') : '');
  }
  return { vis: vis, label: label, secret: secret, snap: snap, el: el, point: point, fire: fire, click: click, type: type, clear: clear,
    key: key, scroll: scroll, read: read, fp: fingerprint, value: function (i) { var e = el(i); return e ? valueOf(e) : null; } };
})();
