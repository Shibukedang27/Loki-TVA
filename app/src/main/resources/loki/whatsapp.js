/* WhatsApp Web recipe helpers. Needs agent.js (window.__lk) first. Works in both layouts:
   wide (chat list + chat side by side, #side / #main) and narrow (one pane at a time, as Loki Browser
   shows it on a phone: no #main, chat replaces the list). Every lookup has a structural fallback. */
if (!window.__wa) window.__wa = (function () {
  var L = window.__lk;
  function q(sel, root) { try { return [].slice.call((root || document).querySelectorAll(sel)); } catch (x) { return []; } }
  function visq(sel, root) { return q(sel, root).filter(L.vis); }
  function lab(e) { var l = L.label(e); return (l.text + ' ' + l.aria).toLowerCase(); }
  function editables() { return visq('[contenteditable="true"],[contenteditable=""],input[type=text],input:not([type]),textarea'); }
  function isSearch(e) {
    return !!(e.closest('#side') && !e.closest('footer')) || /search/.test(lab(e)) ||
      /search/i.test((e.getAttribute('aria-label') || '') + (e.getAttribute('aria-placeholder') || '') + (e.getAttribute('placeholder') || '') + (e.getAttribute('title') || ''));
  }
  function box() {
    var c = visq('#side [contenteditable="true"],#side input[type=text],[aria-label="Search input textbox"],[aria-label*="Search"][contenteditable="true"],' +
      '[aria-placeholder*="Search"],input[aria-label*="Search"],input[placeholder*="Search"]');
    if (c.length) return c[0];
    return editables().filter(isSearch)[0] || null;
  }
  /* The message box. WhatsApp Web's is a Lexical editor: footer div[contenteditable=true][data-tab="10"],
     aria-label "Type a message". Tried most specific first; the first selector that matches wins. */
  var COMPOSE = ['footer div[contenteditable="true"][data-tab="10"]', '[contenteditable="true"][data-tab="10"]',
    'footer [contenteditable="true"][aria-label^="Type a message"]', '[contenteditable="true"][aria-label^="Type a message"]',
    '[contenteditable="true"][aria-placeholder^="Type a message"]', 'footer [contenteditable="true"][role=textbox]',
    'footer [contenteditable="true"]', '#main [role=textbox][contenteditable="true"]'];
  function compose() {
    var main = visq('#main')[0];
    function ok(e) { return !isSearch(e) && !L.secret(e) && !e.closest('#side') && !e.closest('header') && (!main || !!e.closest('#main footer')); }
    for (var i = 0; i < COMPOSE.length; i++) {
      var c = visq(COMPOSE[i]).filter(ok);
      if (c.length) return c[c.length - 1];
    }
    // structural fallback: the lowest editable on screen that isn't the search box
    var all = editables().filter(ok);
    all.sort(function (a, b) { return b.getBoundingClientRect().top - a.getBoundingClientRect().top; });
    return all[0] || null;
  }
  function ctext(c) { return c ? L.value(c) : null; }
  /* what the box looks like, for the log when typing fails */
  function composeInfo() {
    var c = compose(); if (!c) return 'no message box';
    var a = c.attributes, o = [];
    for (var i = 0; i < a.length && o.length < 8; i++) if (a[i].name !== 'style' && a[i].name !== 'class') o.push(a[i].name + '=' + String(a[i].value).slice(0, 30));
    var ae = document.activeElement;
    return c.tagName.toLowerCase() + '[' + o.join(' ') + '] text="' + (ctext(c) || '').slice(0, 30) + '" focused=' + (ae === c || c.contains(ae)) +
      ' hasFocus=' + document.hasFocus() + ' visibility=' + document.visibilityState;
  }
  function rows() {
    var r = visq('#pane-side [role=listitem],#pane-side [role=row],[aria-label="Chat list"] [role=listitem],[aria-label="Chat list"] [role=row],' +
      '[aria-label*="Search results"] [role=listitem],[aria-label*="Search results"] [role=row],[role=grid] [role=row],[role=listbox] [role=option]');
    if (r.length) return r;
    // fallback: things with a title that sit in a scrolling list
    return visq('span[title]').map(function (s) { return s.closest('[role=listitem],[role=row],[tabindex]') || s.parentElement; });
  }
  function titleOf(row) {
    var t = visq('span[title],div[title]', row).map(function (s) { return s.getAttribute('title'); }).filter(function (s) { return s && s.length < 80; });
    return t[0] || '';
  }
  function state() {
    var t = ((document.body && document.body.innerText) || '').toLowerCase();
    if (q('canvas[aria-label*="Scan"],canvas[aria-label*="QR"],[data-ref]').length || t.indexOf('scan to log in') >= 0 ||
      t.indexOf('link with phone number') >= 0 || t.indexOf('log in with phone number') >= 0 || t.indexOf('use whatsapp on your computer') >= 0) return 'login';
    if (box() || compose() || q('#side,#pane-side,[aria-label="Chat list"]').length) return 'ready';
    return 'loading';
  }
  function search(name) {
    var b = box(); if (!b) return 'nobox';
    var r = JSON.parse(L.type(b, name, true));
    return r.ok ? 'ok' : (r.why || 'notyped');
  }
  function results() {
    var seen = [], out = [];
    rows().forEach(function (r) { var t = titleOf(r); if (t && seen.indexOf(t) < 0) { seen.push(t); out.push(t); } });
    return JSON.stringify(out.slice(0, 20));
  }
  function rowOf(title) { return rows().filter(function (r) { return titleOf(r) === title; })[0] || null; }
  /* Opens a chat row the way a finger does: pointer/mouse down+up+click on the deepest element under the row's
     centre, so the events bubble through the row's own handler (WhatsApp opens on a row-level mousedown). */
  function pick(title) {
    var row = rowOf(title);
    if (!row) return 'nf';
    var p = L.point(row);
    var t = document.elementFromPoint(p.cx, p.cy);
    if (!t || !row.contains(t)) t = row.querySelector('span[title]') || row;
    L.fire(t, p.cx, p.cy);
    return JSON.stringify({ ok: true, x: p.x, y: p.y });
  }
  /* Fallback: ArrowDown from the search box into the list, down to the row, then Enter (WhatsApp's keyboard path). */
  function keyPick(title) {
    var b = box(); if (!b) return 'nobox';
    b.focus(); L.key('ArrowDown');
    for (var i = 0; i < 25; i++) {
      var a = document.activeElement;
      if (a && a !== b) {
        var r = a.closest('[role=listitem],[role=row]') || a;
        if (titleOf(r) === title || titleOf(a) === title) { L.key('Enter'); return 'ok'; }
      }
      L.key('ArrowDown');
    }
    return 'nf';
  }
  function same(a, b) {
    function n(x) { return (x || '').toLowerCase().replace(/\(you\)/g, '').replace(/[^\p{L}\p{N} ]/gu, '').replace(/\s+/g, ' ').trim(); }
    a = n(a); b = n(b); return !!a && !!b && (a === b || a.indexOf(b) === 0 || b.indexOf(a) === 0);
  }
  /* the open chat's name, from the #main header (name span, not the "Profile details" button title) */
  function header() {
    var sels = ['#main header span[dir=auto]', '#main header span[title]', 'header span[dir=auto]', 'header span[title]'];
    for (var i = 0; i < sels.length; i++) {
      var h = visq(sels[i]).filter(function (e) { return !e.closest('#side') && !e.closest('[contenteditable]'); })
        .map(function (e) { return (e.getAttribute('title') || e.innerText || '').trim(); }).filter(function (t) { return t && t.length < 80; });
      if (h.length) return h[0];
    }
    var c = compose(); if (!c) return '';
    var pane = c; for (var j = 0; j < 12 && pane.parentElement; j++) pane = pane.parentElement;
    var hh = visq('header span[title],header [dir=auto]', pane);
    return hh.length ? (hh[0].getAttribute('title') || L.label(hh[0]).text) : '';
  }
  /* the chat with [title] is open: its name in the header and a message box under it */
  function opened(title) { return compose() && same(header(), title) ? 'y' : 'n'; }
  function back() {
    var b = visq('[aria-label="Back"],[data-icon="back"],[data-icon="wds-ic-arrow-back"],[data-icon="arrow-back"]');
    if (!b.length) return 'nobtn';
    var t = b[0].closest('button,[role=button]') || b[0]; var p = L.point(t); L.fire(t, p.cx, p.cy); return 'ok';
  }
  function text() { return ctext(compose()); }
  function sendBtn() {
    var i = visq('button[aria-label="Send"],[role=button][aria-label="Send"],[data-icon="send"],[data-icon="wds-ic-send-filled"],[data-icon="send-light"],[aria-label="Send"],[data-testid="send"],[data-testid="compose-btn-send"]');
    if (!i.length) i = visq('footer span[data-icon*="send"],span[data-icon*="send"]');
    if (!i.length) return null;
    return i[0].closest('button,[role=button]') || i[0];
  }
  function send() {
    var b = sendBtn();
    if (b) { var p = L.point(b); L.fire(b, p.cx, p.cy); return JSON.stringify({ ok: true, how: 'button', x: p.x, y: p.y }); }
    var c = compose(); if (!c) return JSON.stringify({ ok: false, why: 'nocompose' });
    c.focus(); L.key('Enter'); return JSON.stringify({ ok: true, how: 'enter' });
  }
  /* outgoing bubbles: data-id starts with "true_" (WhatsApp's own "from me" flag), or .message-out */
  function outgoing() {
    var b = q('[data-id^="true_"],.message-out');
    var cps = q('[data-pre-plain-text]').filter(function (c) { return !b.some(function (x) { return x.contains(c); }); });
    // copyable-text blocks whose row says "from me" another way (tick icons only appear on our own messages)
    cps.forEach(function (c) { var r = c.closest('[role=row]') || c.parentElement; if (r && q('[data-icon^="msg-"],[aria-label=" Sent "],[aria-label=" Delivered "],[aria-label=" Read "]', r).length) b.push(r); });
    return b;
  }
  function bubbleText(m) {
    var t = q('.copyable-text span.selectable-text,span.selectable-text,[data-pre-plain-text] span[dir]', m)[0] || q('[data-pre-plain-text]', m)[0] || m;
    return (t.innerText || '').replace(/\s+/g, ' ').trim();
  }
  function statusOf(m) {
    var lab = q('[aria-label]', m).map(function (e) { return e.getAttribute('aria-label').trim().toLowerCase(); }).join(' ');
    if (q('[data-icon="msg-dblcheck-ack"],[data-icon="msg-dblcheck-read"]', m).length || / read\b|^read\b/.test(lab)) return 'read';
    if (q('[data-icon="msg-dblcheck"]', m).length || /delivered/.test(lab)) return 'delivered';
    if (q('[data-icon="msg-check"]', m).length || /\bsent\b/.test(lab)) return 'sent';
    if (q('[data-icon="msg-time"],[data-icon="msg-time-light"]', m).length || /pending/.test(lab)) return 'pending';
    return '';
  }
  function count(s) {
    var want = (s || '').replace(/\s+/g, ' ').trim();
    return outgoing().filter(function (m) { return bubbleText(m) === want; }).length;
  }
  function last(s) {
    var want = (s || '').replace(/\s+/g, ' ').trim();
    var m = outgoing().filter(function (x) { return bubbleText(x) === want; });
    var e = m[m.length - 1];
    return JSON.stringify(e ? { text: bubbleText(e), status: statusOf(e) } : { text: '', status: '' });
  }
  function invalid() {
    var t = ((document.body && document.body.innerText) || '').toLowerCase();
    return (t.indexOf('phone number shared via url is invalid') >= 0 || t.indexOf("isn't on whatsapp") >= 0) ? 'yes' : 'no';
  }
  return { state: state, box: function () { return box() ? 'y' : 'n'; }, compose: function () { return compose() ? 'y' : 'n'; }, search: search,
    results: results, pick: pick, keyPick: keyPick, opened: opened, same: function (a, b) { return same(a, b) ? 'y' : 'n'; }, header: header, back: back, text: text, send: send, count: count, last: last, invalid: invalid,
    composeEl: compose, composeInfo: composeInfo,
    hasSend: function () { return sendBtn() ? 'y' : 'n'; },
    boxText: function () { var b = box(); return b ? (b.isContentEditable ? b.innerText : b.value || '').replace(/\s+/g, ' ').trim() : ''; },
    /* empties the search box and focuses it, ready for real key events */
    boxPoint: function () { var b = box(); if (!b) return '{}'; var p = L.point(b); L.fire(b, p.cx, p.cy); b.focus();
      if (b.isContentEditable) { var r = document.createRange(); r.selectNodeContents(b); var s = getSelection(); s.removeAllRanges(); s.addRange(r); document.execCommand('delete', false, null); }
      return JSON.stringify(p); },
    boxEl: box };
})();
