// I2P-Tegami web interface. Copyright (C) 2026 Masayuki Hatta. GPL-3.0-or-later.
//
// Plain DOM, no libraries. Text from mail is only ever set with textContent;
// attachments are saved, or opened if they are of a kind that cannot run anything (OPENED). The words are in lang/ (see lang.js).
'use strict';

const $ = (id) => document.getElementById(id);
/** About what fits in MAX_FRAGMENTS (3000) fragments once Base64-encoded and compressed. */
const MAX_ATTACHMENTS = 18 * 1024 * 1024;
const state = { token: null, status: null, identities: [], identity: null, contacts: [], blocked: [], current: null,
  /** The message that the mail being written answers. */ answers: null,
  /** The draft of the mail being written: its ID once it is saved, and how often it was changed, and was as saved. */
  draft: null,
  /** What the chosen pictures tell, by the file; and the search for it. */
  pictures: new Map(), looking: Promise.resolve() };

// ---- API

async function api(method, path, body) {
  const headers = {};
  if (state.token) headers['X-Tegami-Token'] = state.token;
  const opts = { method, headers, credentials: 'same-origin' };
  // the servlet takes only JSON for POST (so that a plain form from another site cannot post)
  if (method === 'POST' && body === undefined) body = {};
  if (body instanceof Blob) {
    headers['Content-Type'] = 'application/octet-stream';
    opts.body = body;
  } else if (body !== undefined) {
    headers['Content-Type'] = 'application/json';
    opts.body = JSON.stringify(body);
  }
  const r = await fetch('api' + path, opts);
  const type = r.headers.get('Content-Type') || '';
  if (!type.startsWith('application/json')) {
    if (!r.ok) throw new Error('HTTP ' + r.status);
    return r.blob();
  }
  const j = await r.json();
  if (!r.ok) {
    const e = new Error(j.reason && hasText('error.' + j.reason)
      ? t('error.' + j.reason, { n: j.detail, size: size(j.detail * 1024) }) : j.error || ('HTTP ' + r.status));
    e.status = r.status;
    throw e;
  }
  return j;
}

// ---- tegami-mail: a page needs a token, which it gets for the code in its address (Door.java). The
// router plugin has the console around it, and gets its token with the status.

const TOKEN = 'tegami-token';

/** What this tab keeps when it is loaded again; nothing where the browser forbids it. */
function kept(value) {
  try {
    if (value === null) sessionStorage.removeItem(TOKEN);
    else if (value !== undefined) sessionStorage.setItem(TOKEN, value);
    return sessionStorage.getItem(TOKEN);
  } catch (e) {
    return null;
  }
}

/** Whether the address had a code. */
async function enter() {
  const m = /^#open=([0-9a-f]+)$/.exec(location.hash);
  if (!m) {
    state.token = kept(); // the page was loaded again
    state.standalone = state.token !== null;
    return false;
  }
  history.replaceState(null, '', location.pathname); // the code stays neither on the screen nor in the history
  kept(null);
  state.token = null;
  const r = await api('POST', '/enter', { code: m[1] });
  state.token = r.token;
  state.standalone = true;
  kept(r.token);
  return true;
}

/** Shows why the page can do no more: the keys of two texts. */
function closed(title, text) {
  kept(null);
  state.token = null;
  for (const [id, key] of [['closed-title', title], ['closed-text', text]]) {
    $(id).dataset.t = key; // for another language
    $(id).textContent = t(key);
  }
  screen('closed');
}

function pageClosed() {
  closed('closed.title', 'closed.text');
}

const q = (o) => '?' + new URLSearchParams(o).toString();

function el(tag, props, ...children) {
  const e = document.createElement(tag);
  if (props) {
    for (const [k, v] of Object.entries(props)) {
      if (k === 'class') e.className = v;
      else if (k.startsWith('on')) e.addEventListener(k.slice(2), v);
      else e[k] = v;
    }
  }
  for (const c of children) {
    if (c !== null && c !== undefined) e.append(c instanceof Node ? c : String(c));
  }
  return e;
}

function when(ms) {
  if (!ms) return '';
  const d = new Date(ms);
  const now = new Date();
  return d.toDateString() === now.toDateString()
    ? d.toLocaleTimeString(locale(), { hour: '2-digit', minute: '2-digit' })
    : d.toLocaleDateString(locale()) + ' ' + d.toLocaleTimeString(locale(), { hour: '2-digit', minute: '2-digit' });
}

function short(addr) {
  return addr ? addr.slice(0, 12) + '…' + addr.slice(-6) : '';
}

function nameOf(addr) {
  const c = state.contacts.find((x) => x.address === addr);
  return c ? c.name : null;
}

function showError(form, e) {
  form.querySelector('.error').textContent = e ? (e.message || String(e)) : '';
}

function notice(text) {
  state.passing = false;
  $('notice').textContent = text || '';
  $('notice').hidden = !text;
}

// ---- screens

function screen(id) {
  for (const s of ['loading', 'closed', 'setup', 'unlock', 'app']) $(s).hidden = s !== id;
  $('lock').hidden = id !== 'app';
  $('quit').hidden = !state.token || !state.standalone;
  if (id !== 'app') wipe();
}

/**
 * Takes what was read from the store off the page, not only out of sight, when it is locked or closed. A mail
 * being written stays if it could not be saved: the lock can come while someone is writing.
 */
function wipe() {
  opened.splice(0).forEach((url) => URL.revokeObjectURL(url));
  if (!unsaved()) {
    state.draft = null;
    $('compose-form').reset();
  } else {
    state.draft.from = writtenFrom();
  }
  $('inbox-search').value = $('sent-search').value = '';
  state.current = null;
  state.contacts = [];
  state.identities = [];
  for (const i of ['m-subject', 'm-from', 'm-signer', 'm-to', 'm-cc', 'm-bcc', 'm-date', 'm-atts', 'm-text', 'm-poses', 'inbox-rows', 'inbox-checked', 'inbox-coming', 'trash-rows', 'draft-rows', 'draft-count', 'sent-rows',
    'contact-rows', 'contact-list', 'identity-list', 'mp-rows', 'mp-user', 'mp-new-text', 'mp-new-user', 'mp-new-pw',
    'qr-name', 'qr', 'qr-address', 'unread', 'new-address-list', 'notice', 'identity', 'c-from', 'c-contact',
    'c-to-names', 'c-cc-names', 'c-bcc-names']) $(i).replaceChildren();
  $('mp-new').hidden = true;
  $('notice').hidden = true;
  $('new-addresses').hidden = true;
  $('reserve-hint').hidden = true;
  clearReserve();
  clearReplace();
  for (const d of document.querySelectorAll('dialog[open]')) d.close();
}

function view(name) {
  if (state.passing) notice('');
  if (state.view === 'compose' && name !== 'compose') saveDraft();
  state.view = name;
  for (const v of document.querySelectorAll('.view')) v.hidden = v.id !== 'v-' + name;
  for (const a of document.querySelectorAll('.side a')) a.classList.toggle('active', a.dataset.view === name);
}

async function refreshStatus() {
  const s = await api('GET', '/status');
  if (s.token) state.token = s.token;
  state.status = s;
  showNode(s.node);
  return s;
}

function showNode(node) {
  const n = $('node');
  n.className = 'pill';
  n.title = '';
  if (node.state === 'running') {
    n.textContent = t('node.peers', { n: node.peers });
    n.classList.add(node.peers > 0 ? 'ok' : 'warn');
    n.title = t('node.this', { destination: node.destination });
  } else if (node.state === 'failed') {
    n.textContent = t('node.failed');
    n.classList.add('bad');
    n.title = node.error || '';
  } else {
    n.textContent = t('node.connecting');
    n.classList.add('warn');
  }
}

async function start() {
  let s;
  try {
    await enter();
  } catch (e) {
    closed('closed.code-title', 'closed.code-text');
    return;
  }
  try {
    s = await refreshStatus();
  } catch (e) {
    if (e.status === 403) {
      pageClosed();
      return;
    }
    $('loading').textContent = t('not-running', { error: e.message });
    return;
  }
  if (!s.mail.initialized) screen('setup');
  else if (!s.mail.unlocked) screen('unlock');
  else await openApp();
}

async function openApp() {
  screen('app');
  showAway();
  if (!state.status.mail.ready) {
    notice(state.standalone && state.status.node.state === 'failed'
      ? t('node.no-router') : t('node.wait'));
    setTimeout(async () => {
      await refreshStatus();
      if (state.status.mail.unlocked) openApp(); else screen('unlock');
    }, 5000);
    return;
  }
  notice('');
  await loadIdentities();
  await loadContacts();
  await showNewAddresses();
  await showReserveHint();
  await loadDrafts();
  if (unsaved()) { // it was locked while this was being written
    $('c-from').value = state.draft.from;
    view('compose');
    saveDraft();
  } else if (state.identities.length === 0) {
    view('identities');
    renderIdentities();
    notice(t('identities.first'));
  } else {
    await showInbox();
  }
}

// ---- identities

async function loadIdentities() {
  state.identities = await api('GET', '/identities');
  if (!state.identities.some((i) => i.address === state.identity)) {
    state.identity = state.identities.length ? state.identities[0].address : null;
  }
  const sel = $('identity');
  sel.replaceChildren(...state.identities.map((i) =>
    el('option', { value: i.address, selected: i.address === state.identity }, i.name)));
  const from = $('c-from');
  from.replaceChildren(...state.identities.map((i) =>
    el('option', { value: i.address, selected: i.address === state.identity }, i.name)),
  el('option', { value: '' }, t('anonymous')));
}

// copies a text and says so on the button; where the browser gives a page no
// clipboard (not on 127.0.0.1 or https), selects the text to copy by hand
async function copy(button, text, shown) {
  const label = button.dataset.label || button.textContent;
  button.dataset.label = label;
  try {
    await navigator.clipboard.writeText(text);
    button.textContent = t('copied');
  } catch (e) {
    getSelection().selectAllChildren(shown);
    button.textContent = t('copy.by-hand');
  }
  clearTimeout(button.copied);
  button.copied = setTimeout(() => { button.textContent = label; }, 2500);
}

function renderIdentities() {
  $('identity-list').replaceChildren(...state.identities.map((i) => el('div', { class: 'ident-card' },
    el('strong', null, i.name),
    el('div', { class: 'addr' }, i.mailAddress),
    el('div', { class: 'bar' },
      el('button', { class: 'quiet', onclick: (e) =>
        copy(e.target, i.mailAddress, e.target.closest('.ident-card').querySelector('.addr')) }, t('identities.copy')),
      el('button', { class: 'quiet', onclick: () => showQr(i) }, t('identities.qr')),
      el('span', { class: 'muted' }, i.published ? t('identities.published', { when: when(i.published) })
        : t('identities.unpublished')),
      el('span', { class: 'spacer' }),
      el('button', { class: 'quiet', onclick: async () => {
        await api('POST', '/identities/publish', { identity: i.address });
        notice(t('identities.publishing', { name: i.name }));
      } }, t('identities.publish')),
      el('button', { class: 'quiet', onclick: () => renameIdentity(i) }, t('identities.rename')),
      el('button', { class: 'danger', onclick: () => deleteIdentity(i) }, t('delete'))),
    reserveOf(i), replaceOf(i), unwantedOf(i))));
}

/** The reserve key of an identity: whether the user has a copy, and whether it is still here. */
function reserveOf(i) {
  const r = i.reserve;
  return el('p', { class: 'reserve' },
    el('span', { class: 'muted' }, r.copied ? t(r.here ? 'reserve.copied' : 'reserve.only-copy', { when: when(r.copied) })
      : t('reserve.none')), ' ',
    r.here ? el('button', { class: 'quiet', onclick: () => showReserve(i) }, t('reserve.show')) : null, ' ',
    el('button', { class: 'quiet', onclick: () => reserveDialog(i) }, t('reserve.check-copy')));
}

async function showReserve(i) {
  if (!confirm(t('reserve.ask'))) return;
  const password = await askPassword(t('reserve.password', { name: i.name }));
  if (password === null) return;
  try {
    reserveDialog(i, await api('POST', '/identities/reserve', { identity: i.address, password }));
  } catch (e) {
    notice(e.message);
  }
}

/** Shows a copy, if there is one to show, and reads what the user has written down. */
function reserveDialog(i, copy) {
  const d = $('reserve-dialog');
  $('rk-name').textContent = t('reserve.title', { name: i.name });
  $('rk-show').hidden = !copy;
  if (copy) {
    $('rk-qr').replaceChildren(qrImage(copy.rows, t('reserve.qr')));
    $('rk-copy').textContent = copy.copy;
    $('rk-address').textContent = i.mailAddress;
  }
  $('rk-typed').value = '';
  $('rk-result').textContent = '';
  $('rk-forget').hidden = true;
  const check = async (forget) => {
    try {
      const now = await api('POST', '/identities/reserve/check', { identity: i.address, copy: $('rk-typed').value, forget });
      $('rk-result').className = '';
      $('rk-result').textContent = t(forget ? 'reserve.forgotten' : 'reserve.right');
      $('rk-forget').hidden = !now.reserve.here;
      if (forget) $('rk-show').hidden = true;
    } catch (e) {
      $('rk-result').className = 'error';
      $('rk-result').textContent = e.message;
      $('rk-forget').hidden = true;
    }
  };
  $('rk-typed').oninput = () => { $('rk-forget').hidden = true; $('rk-result').textContent = ''; };
  $('rk-form').onsubmit = (e) => { e.preventDefault(); check(false); };
  $('rk-forget').onclick = () => { if (confirm(t('reserve.forget-ask'))) check(true); };
  $('rk-print').onclick = () => {
    document.body.classList.add('copy-only');
    window.print();
    document.body.classList.remove('copy-only');
  };
  $('rk-close').onclick = () => d.close();
  d.onclose = async () => {
    clearReserve();
    if (!$('v-identities').hidden) {
      await loadIdentities();
      renderIdentities();
    }
  };
  d.showModal();
}

function clearReserve() {
  $('rk-qr').replaceChildren();
  for (const x of ['rk-copy', 'rk-address', 'rk-name', 'rk-result']) $(x).textContent = '';
  $('rk-typed').value = '';
}

/** Replacing the signing key of an identity, and a warning if that was done somewhere else. */
function replaceOf(i) {
  return el('div', { class: 'reserve' },
    i.elsewhere ? el('p', { class: 'notice-box' }, t('replace.elsewhere')) : null,
    el('p', null,
      i.replaced ? el('span', { class: 'muted' }, t('replace.when', { when: when(i.replaced) })) : null, ' ',
      el('button', { class: 'quiet', onclick: () => replaceDialog(i) }, t('replace'))));
}

function replaceDialog(i) {
  const d = $('replace-dialog');
  const busy = (on) => { for (const b of d.querySelectorAll('button')) b.disabled = on; };
  clearReplace();
  $('rp-name').textContent = t('replace.title', { name: i.name });
  $('rp-form').hidden = false;
  $('rp-tell').hidden = true;
  $('rp-copy-row').hidden = i.reserve.here;
  $('rp-copy').required = !i.reserve.here;
  $('rp-form').onsubmit = async (e) => {
    e.preventDefault();
    const password = await askPassword(t('replace.password', { name: i.name }));
    if (password === null) return;
    $('rp-result').className = '';
    $('rp-result').textContent = t('replace.working');
    busy(true);
    try {
      await api('POST', '/identities/replace', { identity: i.address, password,
        copy: i.reserve.here ? undefined : $('rp-copy').value });
      $('rp-copy').value = '';
      await askWhomToTell(i);
    } catch (x) {
      $('rp-result').className = 'error';
      $('rp-result').textContent = x.message;
    }
    busy(false);
  };
  $('rp-cancel').onclick = () => d.close();
  $('rp-close').onclick = () => d.close();
  d.oncancel = (e) => { if ($('rp-go').disabled) e.preventDefault(); }; // while the key is being made
  d.onclose = async () => {
    clearReplace();
    if (!$('v-identities').hidden) {
      await loadIdentities();
      renderIdentities();
    }
  };
  busy(false);
  d.showModal();
}

/** After a key was replaced: who gets a mail about it. Nobody is told unasked. */
async function askWhomToTell(i) {
  const people = await api('GET', '/identities/correspondents?identity=' + i.address);
  $('rp-form').hidden = true;
  $('rp-tell').hidden = false;
  $('rp-some').hidden = $('rp-send').hidden = !people.length;
  $('rp-close').textContent = t(people.length ? 'replace.tell-nobody' : 'close');
  $('rp-subject').value = t('replace.mail-subject');
  $('rp-text').value = t('replace.mail-text');
  $('rp-people').replaceChildren(...people.map((p) => el('label', { class: 'check' },
    el('input', { type: 'checkbox', value: p.address, checked: p.name !== null }), ' ',
    el('span', p.name === null ? { class: 'addr' } : null, p.name === null ? p.address : p.name))));
  $('rp-tell').onsubmit = async (e) => {
    e.preventDefault();
    const to = [...$('rp-people').querySelectorAll('input:checked')].map((x) => x.value);
    $('rp-told').textContent = to.length ? '' : t('replace.tell-none');
    if (!to.length) return;
    try {
      await api('POST', '/identities/tell', { identity: i.address, to, subject: $('rp-subject').value, text: $('rp-text').value });
      $('replace-dialog').close();
      notice(t('replace.telling', { n: to.length }));
    } catch (x) {
      $('rp-told').textContent = x.message;
    }
  };
}

function clearReplace() {
  for (const x of ['rp-name', 'rp-result', 'rp-told', 'rc-address', 'rc-result']) $(x).textContent = '';
  for (const x of ['rp-copy', 'rp-subject', 'rp-text', 'rc-copy', 'rc-name']) $(x).value = '';
  $('rp-people').replaceChildren();
}

/** Getting an address back: first whose copy it is, then its name here. */
function recoverDialog() {
  const d = $('recover-dialog');
  let found = null;
  const step = (address) => {
    found = address;
    $('rc-found').hidden = !address;
    $('rc-address').textContent = address ? address + '@tegami' : '';
    $('rc-name').required = !!address;
    $('rc-go').textContent = t(address ? 'recover.do' : 'recover.check');
  };
  const busy = (on) => { $('rc-go').disabled = $('rc-cancel').disabled = $('rc-copy').readOnly = on; };
  clearReplace();
  step(null);
  busy(false);
  $('rc-copy').oninput = () => { $('rc-result').textContent = ''; step(null); };
  $('rc-form').onsubmit = async (e) => {
    e.preventDefault();
    busy(true);
    $('rc-result').className = '';
    $('rc-result').textContent = found ? t('replace.working') : '';
    try {
      if (!found) {
        step((await api('POST', '/identities/recover/address', { copy: $('rc-copy').value })).address);
        $('rc-name').focus();
      } else {
        const i = await api('POST', '/identities/recover', { name: $('rc-name').value, copy: $('rc-copy').value });
        d.close();
        state.identity = i.address;
        await loadIdentities();
        renderIdentities();
        notice(t('recover.done', { name: i.name }));
      }
    } catch (x) {
      $('rc-result').className = 'error';
      $('rc-result').textContent = x.message;
    }
    busy(false);
  };
  $('rc-cancel').onclick = () => d.close();
  d.oncancel = (e) => { if ($('rc-go').disabled) e.preventDefault(); };
  d.onclose = clearReplace;
  d.showModal();
}

async function showReserveHint() {
  $('reserve-hint').hidden = !(await api('GET', '/identities/reserve/hint')).show;
}

/** What strangers have to do to write to an identity. */
function unwantedOf(i) {
  const set = async (change, done) => {
    try {
      await api('POST', '/identities/unwanted', { identity: i.address, ...change });
      notice(done);
    } catch (e) {
      notice(e.message);
    }
    await loadIdentities();
    renderIdentities();
  };
  return el('details', { class: 'unwanted', open: state.unwantedOpen === i.address,
    ontoggle: (e) => { if (e.target.open) state.unwantedOpen = i.address; } },
    el('summary', null, t('unwanted')),
    el('label', { class: 'check' },
      el('input', { type: 'checkbox', checked: i.anonymous, onchange: (e) => set({ anonymous: e.target.checked },
        t(e.target.checked ? 'unwanted.anonymous-on' : 'unwanted.anonymous-off', { name: i.name })) }),
      t('unwanted.anonymous')),
    el('p', { class: 'muted' }, t('unwanted.anonymous-text')),
    el('label', null, t('unwanted.work'),
      el('select', { onchange: (e) => set({ work: Number(e.target.value) }, t('unwanted.work-set')) },
        ...[16, 18, 20].map((bits) =>
          el('option', { value: String(bits), selected: bits === i.work }, t('unwanted.work-' + bits))))),
    el('p', { class: 'muted' }, t('unwanted.work-text')));
}

// the address as a QR code, for the camera of a phone
async function showQr(i) {
  let rows;
  try {
    rows = (await api('GET', '/identities/qr' + q({ identity: i.address }))).rows;
  } catch (e) {
    notice(e.message);
    return;
  }
  $('qr').replaceChildren(qrImage(rows, t('qr.label', { address: i.mailAddress })));
  $('qr-name').textContent = i.name;
  $('qr-address').textContent = i.mailAddress;
  $('qr-dialog').showModal();
}

function qrImage(rows, label) {
  const ns = 'http://www.w3.org/2000/svg';
  const svg = document.createElementNS(ns, 'svg');
  svg.setAttribute('viewBox', '0 0 ' + rows.length + ' ' + rows.length);
  svg.setAttribute('shape-rendering', 'crispEdges');
  svg.setAttribute('role', 'img');
  svg.setAttribute('aria-label', label);
  const path = document.createElementNS(ns, 'path');
  path.setAttribute('fill', '#2b2622');
  path.setAttribute('d', rows.map((r, y) => [...r].map((c, x) => (c === '1' ? 'M' + x + ' ' + y + 'h1v1h-1z' : ''))
    .join('')).join(''));
  svg.append(path);
  return svg;
}

async function renameIdentity(i) {
  const name = prompt(t('identities.rename-ask', { name: i.name }), i.name);
  if (name === null || name.trim() === '' || name.trim() === i.name) return;
  try {
    await api('POST', '/identities/rename', { identity: i.address, name: name.trim() });
  } catch (e) {
    notice(e.message);
    return;
  }
  await loadIdentities();
  renderIdentities();
}

async function deleteIdentity(i) {
  const typed = prompt(t('identities.delete-ask', { name: i.name, address: i.mailAddress }));
  if (typed === null) return;
  if (typed.trim() !== i.name) {
    notice(t('identities.delete-mismatch'));
    return;
  }
  const password = await askPassword(t('identities.delete-password', { name: i.name }));
  if (password === null) return;
  try {
    await api('POST', '/identities/delete', { identity: i.address, password });
  } catch (e) {
    notice(e.message);
    return;
  }
  notice(t('identities.deleted', { name: i.name }));
  await loadIdentities();
  renderIdentities();
}

/** The address an identity had until 0.3.0 counts as its own: old mail names it. */
function isMine(address) {
  const i = state.identities.find((x) => x.address === state.identity);
  return address === state.identity || !!i && address === i.oldAddress;
}

// after the update to 0.4.0, until the user says that they know
async function showNewAddresses() {
  const changed = await api('GET', '/identities/new');
  $('new-addresses').hidden = changed.length === 0;
  $('new-address-list').replaceChildren(...changed.map((c) => el('div', null, el('strong', null, c.name),
    el('div', { class: 'addr' }, c.address + '@tegami'))));
}

// ---- contacts

async function loadContacts() {
  state.contacts = await api('GET', '/contacts');
  state.blocked = await api('GET', '/blocked');
  const writable = state.contacts.filter((c) => !c.old);
  $('contact-list').replaceChildren(...writable.map((c) =>
    el('option', { value: c.address + '@tegami' }, c.name)));
  $('c-contact-row').hidden = writable.length === 0;
  $('c-contact').replaceChildren(el('option', { value: '' }, t('write.choose')),
    ...[...writable].sort((a, b) => a.name.localeCompare(b.name)).map((c) =>
      // two contacts may have the same name
      el('option', { value: c.address + '@tegami', title: c.address }, t('named.short', { name: c.name, address: short(c.address) }))));
  showRecipients();
}

const FIELDS = ['to', 'cc', 'bcc'];
/** The field a contact is added to: the one the cursor was in last. */
let field = 'to';

function addressesIn(name) {
  return $('compose-form').elements[name].value.split(/[\s,;]+/).filter((a) => a);
}

/** Whose addresses they are, as far as the contacts say. */
function showRecipients() {
  for (const name of FIELDS) {
    const names = addressesIn(name).map((a) => a.toLowerCase().replace(/@tegami$/, ''));
    $('c-' + name + '-names').textContent = names.some((a) => nameOf(a) !== null || isBlocked(a))
      ? names.map((a) => nameOf(a) || t('write.not-in-contacts')).map((name, i) =>
        (isBlocked(names[i]) ? t('write.blocked', { name }) : name)).join(', ') : '';
  }
  $('c-test').hidden = !FIELDS.some((name) => addressesIn(name).some((a) => a.toLowerCase().replace(/@tegami$/, '') === state.status.testAddress));
}

/** A mail to the address that answers by itself. */
function tryOut() {
  if (!state.identity) { // nobody could be answered
    notice(t('identities.first'));
    return;
  }
  compose({ to: state.status.testAddress + '@tegami', subject: t('try.subject'), text: t('try.text') });
}

function addRecipient(address) {
  if (address && !addressesIn(field).includes(address)) {
    $('compose-form').elements[field].value = [...addressesIn(field), address].join(', ');
  }
  showRecipients();
}

function isBlocked(address) {
  return state.blocked.includes(address);
}

/** Blocks an address, after asking, or takes its mail again. */
async function block(address, blocked) {
  const who = nameOf(address) || short(address);
  if (blocked && !confirm(t('block.ask', { name: who }))) return false;
  try {
    state.blocked = await api('POST', '/blocked', { address, blocked });
  } catch (e) {
    notice(e.message);
    return false;
  }
  notice(t(blocked ? 'block.done' : 'block.undone', { name: who }));
  return true;
}

function renderContacts() {
  $('contact-rows').replaceChildren(...state.contacts.map((c) => el('tr', null,
    el('td', null, c.name, c.old ? el('div', { class: 'muted', title: t('contacts.old-hint') }, t('contacts.old')) : null,
      isBlocked(c.address) ? el('div', { class: 'muted' }, t('contacts.blocked')) : null),
    el('td', { class: 'addr', title: c.address }, c.address),
    el('td', null, c.old ? null : el('button', { class: 'quiet', onclick: () => compose({ to: c.address + '@tegami' }) }, t('nav.write')),
      ' ', el('button', { class: 'danger', onclick: async () => {
        if (!confirm(t('contacts.remove-ask', { name: c.name }))) return;
        state.contacts = await api('POST', '/contacts/delete', { address: c.address });
        await loadContacts();
        renderContacts();
      } }, t('contacts.remove'))))));
}

// ---- inbox and messages

/** The last search or list asked for: an answer that comes after it is too old to show. */
let asked = 0;

async function showInbox(background) {
  if (!background) view('inbox');
  if (!state.identity) return;
  const words = $('inbox-search').value.trim();
  const turn = ++asked;
  // a refresh by the page itself says so, and does not keep the store from locking when idle
  const list = words ? await api('POST', '/messages/search' + (background ? '?background=1' : ''), { identity: state.identity, words })
    : await api('GET', '/messages' + q(background ? { identity: state.identity, background: 1 } : { identity: state.identity }));
  if (turn !== asked) return;
  if (!words) {
    const unread = list.filter((m) => !m.seen).length;
    $('unread').textContent = unread ? '(' + unread + ')' : '';
  }
  $('inbox-try').hidden = list.length > 0 || !!words || state.status.mail.movedAway;
  $('inbox-empty').hidden = list.length > 0;
  $('inbox-empty').textContent = t(words ? 'search.none' : 'inbox.empty');
  $('inbox-rows').replaceChildren(...list.map((m) => mailRow(m)));
  const coming = words ? [] : await api('GET', '/incoming' + q({ identity: state.identity, background: 1 }));
  if (turn !== asked) return;
  $('inbox-coming').replaceChildren(...coming.map((c) =>
    el('p', null, t(c.stalled ? 'inbox.stalled' : 'inbox.coming', { have: c.have, of: c.of, when: when(c.last) }), ' ',
      c.stalled ? el('button', { class: 'quiet', onclick: () => dropIncoming(c) }, t('inbox.drop')) : null)));
  await showInboxes();
}

/** When mail was looked for, and how much of it is unread at each address. */
async function showInboxes() {
  const all = await api('GET', '/identities/inboxes' + q({ background: 1 }));
  const mine = all.find((i) => i.address === state.identity);
  $('inbox-checked').textContent = !mine ? '' : mine.checked ? t('inbox.checked', { when: when(mine.checked) }) : t('inbox.not-checked');
  for (const o of $('identity').options) {
    const name = (state.identities.find((i) => i.address === o.value) || {}).name;
    const { unseen } = all.find((i) => i.address === o.value) || {};
    const text = name + (unseen ? ' (' + unseen + ')' : '');
    if (name !== undefined && o.textContent !== text) o.textContent = text;
  }
}

async function dropIncoming(c) {
  if (!confirm(t('inbox.drop-ask', { have: c.have }))) return;
  try {
    await api('POST', '/incoming/drop', { identity: state.identity, id: c.id });
  } catch (e) {
    notice(e.message);
  }
  await showInbox();
}

/** A notice that is gone once the user goes on. */
function passing(text) {
  notice(text);
  state.passing = true;
}

/** A received mail in a list, with more cells after it. */
function mailRow(m, ...more) {
  // only the signature says who sent it: the From header is whatever the sender wrote
  const from = m.signer ? (nameOf(m.signer) || t('inbox.unknown', { address: short(m.signer) })) : t('anonymous');
  return el('tr', { class: 'click' + (m.seen ? '' : ' unread'), onclick: (e) => { if (!e.target.closest('button')) openMessage(m.id); } },
    el('td', { title: !m.signer ? '' : m.from ? t('inbox.header', { address: m.signer, from: m.from }) : m.signer }, from),
    el('td', null, (m.subject || t('no-subject')) + (m.attachments ? '  📎' : '')),
    el('td', null, when(m.received)), ...more);
}

// ---- the trash, which mail programs see and fill as well

async function showTrash(background) {
  if (!background) view('trash');
  if (!state.identity) return;
  const turn = ++asked;
  const list = await api('GET', '/trash' + q(background ? { identity: state.identity, background: 1 } : { identity: state.identity }));
  if (turn !== asked) return;
  $('trash-none').hidden = list.length > 0;
  $('trash-empty').disabled = !list.length;
  $('trash-rows').replaceChildren(...list.map((m) => mailRow(m,
    el('td', null, el('button', { class: 'quiet', onclick: () => putBack(m.id) }, t('trash.put-back'))))));
}

async function putBack(id) {
  await api('POST', '/message/restore', { identity: state.identity, id });
  await showTrash();
  passing(t('trash.is-back'));
}

async function openMessage(id) {
  const m = await api('GET', '/message' + q({ identity: state.identity, id }));
  state.current = m;
  state.currentKind = 'inbox';
  view('message');
  $('m-notkept').hidden = true;
  $('m-subject').textContent = m.subject || t('no-subject');
  $('m-from').textContent = m.signer
    ? t('named', { name: nameOf(m.signer) || t('mail.not-in-contacts'), address: m.signer })
      + (m.oldSigner ? '  ' + t('mail.old-address') : '')
    : m.unproven ? t('mail.unproven-' + m.unproven.why, { address: m.unproven.address, name: nameOf(m.unproven.address) || t('mail.not-in-contacts') })
      : t('mail.not-signed');
  $('m-signer-label').textContent = t('mail.from-header');
  $('m-signer').textContent = (m.from || '—') + (m.signer && m.from && !headerMatches(m.from, m.signer)
    ? '  ' + t('mail.header-differs') : '');
  // whom the sender says it went to
  people('to', m.toAddresses, m.to || '—');
  people('cc', m.ccAddresses, m.cc);
  people('bcc', []);
  const all = [...m.toAddresses, ...m.ccAddresses];
  m.blind = !all.some(isMine);
  $('m-blind').hidden = !m.blind;
  const claimed = m.signer && !nameOf(m.signer) ? claimedName(m.from) : '';
  const posed = claimed ? state.contacts.find((c) => plain(c.name) === plain(claimed)) : null;
  $('m-poses').hidden = !posed;
  $('m-poses').textContent = posed ? t('mail.poses', { name: posed.name }) : '';
  $('m-date').textContent = m.date || when(m.received);
  $('m-text').textContent = m.text;
  const identity = state.identity;
  showAttachments(m.attachments, (a) => '/attachment' + q({ identity, id, index: a.index }));
  $('put-back').hidden = !m.trashed;
  $('delete').textContent = t(m.trashed ? 'trash.for-good' : 'delete');
  $('reply').hidden = false;
  $('reply').disabled = !m.signer || m.oldSigner;
  $('reply-all').hidden = !m.signer || m.oldSigner || !all.some((a) => !isMine(a) && a !== m.signer);
  $('add-sender').hidden = !m.signer || m.oldSigner || !!nameOf(m.signer);
  showBlock();
  api('POST', '/message/seen', { identity: state.identity, id, seen: true }).catch(() => {});
}

function showBlock() {
  const m = state.current;
  $('block').hidden = !m.signer || m.oldSigner || state.identities.some((i) => i.address === m.signer);
  $('block').textContent = m.signer && isBlocked(m.signer) ? t('mail.unblock') : t('mail.block');
}

/** Fills To, Cc or Bcc of the message shown: addresses with their names, or the text if there are none. */
function people(kind, addresses, text) {
  const rows = addresses.map((a) => {
    const r = typeof a === 'string' ? { address: a } : a;
    return el('div', null, nameOf(r.address) ? t('named', { name: nameOf(r.address), address: r.address }) : r.address,
      r.state ? el('span', { class: 'status-' + r.look }, '  ' + r.state) : null);
  });
  $('m-' + kind).replaceChildren(...rows);
  if (!rows.length) $('m-' + kind).textContent = text || '';
  if (kind !== 'to') $('m-' + kind).hidden = $('m-' + kind + '-label').hidden = !rows.length && !text;
}

/** How far the copy for one recipient got. */
function stateOf(r) {
  if (r.delivered) return t('state.delivered', { when: when(r.delivered) });
  if (r.status === 'waiting' && r.due > Date.now()) return t('state.due', { when: when(r.due) });
  return withError(r.progress ? t('state.sending-part', r.progress) : t('state.' + r.status), r.error);
}

/** The commonest of the reasons in the records of sent mail, which are in English. */
const FAILURES = [[/^no key bundle found/, 'no-keys'], [/^store failed/, 'not-stored'], [/more proof of work/, 'work'],
  [/^interrupted$/, 'interrupted'], [/^cancelled$/, 'cancelled'], [/address of the old form/, 'old-address']];

function withError(text, error) {
  if (error === 'cancelled' && text === t('state.failed')) return t('state.cancelled');
  const known = FAILURES.find(([words]) => words.test(error || ''));
  return error ? t('state.error', { state: text, error: known ? t('failure.' + known[1]) : error }) : text;
}

async function openSent(id) {
  const m = await api('GET', '/sent/message' + q({ id }));
  state.current = m;
  state.currentKind = 'sent';
  view('message');
  const fromId = state.identities.find((i) => i.address === m.from);
  $('m-subject').textContent = m.subject || t('no-subject');
  $('m-from').textContent = !m.from ? t('anonymous')
    : fromId ? t('named', { name: fromId.name, address: m.from }) : m.from;
  $('m-signer-label').textContent = t('mail.signed');
  $('m-signer').textContent = t(m.signed ? 'mail.yes' : 'mail.no');
  for (const kind of FIELDS) {
    people(kind, m.recipients.filter((r) => r.kind === kind).map((r) =>
      ({ address: r.address, state: stateOf(r), look: r.delivered ? 'delivered' : r.status })), kind === 'to' ? '—' : '');
  }
  $('m-blind').hidden = true;
  $('m-poses').hidden = true;
  $('m-date').textContent = m.date || when(m.time);
  $('m-notkept').hidden = m.kept;
  $('m-text').textContent = m.kept ? m.text : '';
  showAttachments(m.kept ? m.attachments : [], (a) => '/sent/attachment' + q({ id, index: a.index }));
  $('put-back').hidden = true;
  $('delete').textContent = t('delete');
  $('reply').hidden = true;
  $('reply-all').hidden = true;
  $('add-sender').hidden = true;
  $('block').hidden = true;
}

// ---- settings

/** A time in minutes, in the largest unit that fits. */
function duration(minutes) {
  if (minutes % 1440 === 0) return t('settings.days', { n: minutes / 1440 });
  return minutes % 60 === 0 ? t('settings.hours', { n: minutes / 60 }) : t('settings.minutes', { n: minutes });
}

async function showSettings() {
  view('settings');
  const s = await api('GET', '/settings');
  $('s-autolock').replaceChildren(...[0, 5, 15, 30, 60, 240, 1440].map((m) =>
    el('option', { value: String(m) }, m ? duration(m) : t('settings.never'))));
  $('s-keep-sent').checked = s.keepSentContent;
  $('s-autolock').value = String(s.autoLockMinutes);
  $('s-relays').value = s.relays;
  $('s-delay-deletions').checked = s.delayDeletions;
  $('s-confirm').checked = s.confirmDelivery;
  const status = await refreshStatus();
  $('s-version').textContent = 'I2P-Tegami ' + status.version;
  const r = status.relays;
  $('s-relays-status').textContent = r.mode === 'off' ? t('relays.is-off')
    : t(r.inUse ? 'relays.in-use' : 'relays.not-yet', { known: r.known, needed: r.needed })
      + (r.relaying ? ' ' + t('relays.relaying') : '');
  showBlocked();
  $('mp-new').hidden = true;
  await showMailPrograms();
}

function showBlocked() {
  $('s-blocked-none').hidden = state.blocked.length > 0;
  $('s-blocked').hidden = state.blocked.length === 0;
  $('s-blocked-rows').replaceChildren(...state.blocked.map((a) => el('tr', null,
    el('td', null, nameOf(a) || '—'),
    el('td', { class: 'addr', title: a }, a),
    el('td', null, el('button', { class: 'quiet', onclick: async () => {
      if (await block(a, false)) showBlocked();
    } }, t('blocked.undo'))))));
}

async function showMailPrograms() {
  const m = await api('GET', '/mailservers');
  const rows = [];
  const pair = (k, v) => [el('dt', null, k), el('dd', null, v)];
  const server = (port) => (port ? t('programs.server', { host: '127.0.0.1', port: String(port) }) : t('programs.off'));
  if (m.error) rows.push(...pair(t('programs.problem'), m.error));
  rows.push(...pair(t('programs.imap'), server(m.imapPort)));
  rows.push(...pair(t('programs.smtp'), server(m.smtpPort)));
  if (m.fingerprint) rows.push(...pair(t('programs.certificate'), m.fingerprint));
  $('mp-servers').replaceChildren(...rows);
  const name = (a) => (state.identities.find((i) => i.address === a) || {}).name || short(a);
  const list = await api('GET', '/apppasswords');
  $('mp-rows').replaceChildren(...list.map((p) => el('tr', null,
    el('td', null, name(p.identity)),
    el('td', null, p.label || '—'),
    el('td', null, when(p.created)),
    el('td', null, el('button', { class: 'danger', onclick: async () => {
      if (!confirm(t('programs.withdraw-ask'))) return;
      await api('POST', '/apppasswords/delete', { id: p.id });
      showMailPrograms();
    } }, t('programs.withdraw'))))));
  const chosen = $('mp-identity').value || state.identity;
  $('mp-identity').replaceChildren(...state.identities.map((i) =>
    el('option', { value: i.address, selected: i.address === chosen }, t('named.short', { name: i.name, address: short(i.address) }))));
  showMailUser();
}

// the user name a mail program logs in with
function showMailUser() {
  const address = $('mp-identity').value;
  $('mp-user').textContent = address ? address + '@tegami' : '—';
  $('mp-user-copy').disabled = !address;
}

// the name in a From header, which holds whatever the sender wrote
function claimedName(from) {
  const at = (from || '').lastIndexOf('<');
  return at < 0 ? '' : from.slice(0, at).trim().replace(/^"(.*)"$/, '$1').replace(/\\([\\"])/g, '$1').trim();
}

/** A name without case, width, spaces and invisible characters, to see whether two look alike. */
const plain = (s) => s.normalize('NFKC').replace(/[\s\p{Cf}]/gu, '').toLowerCase();

// whether a From header names the address that signed the mail
function headerMatches(from, signer) {
  const m = /<([^>]*)>/.exec(from);
  const addr = (m ? m[1] : from).trim().toLowerCase();
  return addr === (signer + '@tegami').toLowerCase();
}

// asks for the password in a dialog, so that it is not shown as it is typed
function askPassword(text) {
  return new Promise((resolve) => {
    const d = $('pw-dialog');
    $('pw-text').textContent = text;
    $('pw-input').value = '';
    d.onclose = () => {
      const v = d.returnValue === 'ok' ? $('pw-input').value : null;
      $('pw-input').value = '';
      resolve(v);
    };
    d.showModal();
  });
}

function size(n) {
  const [value, unit] = n < 1024 ? [n, 'B'] : n < 1048576 ? [n / 1024, 'KiB'] : [n / 1048576, 'MiB'];
  return value.toLocaleString(locale(), { maximumFractionDigits: 1 }) + ' ' + unit;
}

/**
 * The attachments that open in a tab, by the end of their names, and what the browser then takes them for. Such a
 * tab counts as a page of ours, so nothing may be here that can hold scripts: HTML, SVG and XML above all. Nor
 * PDF, which can lead the program that shows it to the clear net. What the sender says it is does not matter.
 */
const OPENED = {
  png: 'image/png', jpg: 'image/jpeg', jpeg: 'image/jpeg', gif: 'image/gif', webp: 'image/webp', bmp: 'image/bmp',
  txt: 'text/plain', text: 'text/plain', log: 'text/plain', md: 'text/plain', csv: 'text/plain', patch: 'text/plain',
  diff: 'text/plain',
  mp3: 'audio/mpeg', m4a: 'audio/mp4', ogg: 'audio/ogg', oga: 'audio/ogg', opus: 'audio/ogg', wav: 'audio/wav',
  flac: 'audio/flac', mp4: 'video/mp4', m4v: 'video/mp4', webm: 'video/webm', ogv: 'video/ogg',
};

function openedAs(name) {
  const end = /\.([a-z0-9]+)$/i.exec(name || '');
  return end && Object.hasOwn(OPENED, end[1].toLowerCase()) ? OPENED[end[1].toLowerCase()] : null;
}

/** The attachments of the message on the screen; {@code path} makes the request for one of them. */
function showAttachments(list, path) {
  $('m-atts').replaceChildren(...list.map((a) => {
    const what = a.name + ' (' + size(a.size) + ')';
    const get = () => download(path(a), a.name).catch((e) => notice(e.message));
    return openedAs(a.name)
      ? el('li', null,
        el('button', { class: 'quiet open', title: t('mail.open'), onclick: () => openAttachment(path(a), a.name) }, what),
        el('button', { class: 'quiet save', title: t('mail.save'), 'aria-label': t('mail.save-this', { name: a.name }), onclick: get }, '⬇'))
      : el('li', null, el('button', { class: 'quiet', title: t('mail.save'), onclick: get }, '⬇ ' + what));
  }));
}

/** What is open in other tabs, until the mail is locked. */
const opened = [];

async function openAttachment(path, name) {
  try {
    let blob = await api('GET', path);
    const type = openedAs(name);
    blob = type === 'text/plain' ? new Blob([textOf(await blob.arrayBuffer())], { type: 'text/plain;charset=utf-8' })
      : new Blob([blob], { type });
    const url = URL.createObjectURL(blob);
    opened.push(url);
    const a = el('a', { href: url, target: '_blank', rel: 'noopener' });
    document.body.append(a);
    a.click();
    a.remove();
  } catch (e) {
    notice(e.message);
  }
}

/** A text file does not say how it is encoded. */
function textOf(bytes) {
  const b = new Uint8Array(bytes);
  const utf16 = b[0] === 0xff && b[1] === 0xfe ? 'utf-16le' : b[0] === 0xfe && b[1] === 0xff ? 'utf-16be' : null;
  // ISO-2022-JP is ASCII as well, but for its escapes: ESC $ comes before the first kanji
  const jis = b.some((c, i) => c === 0x1b && b[i + 1] === 0x24);
  for (const encoding of [utf16 || (jis ? 'iso-2022-jp' : 'utf-8'), 'shift_jis', 'euc-jp']) {
    try {
      return new TextDecoder(encoding, { fatal: true }).decode(bytes);
    } catch (e) {
      // the next one
    }
  }
  return new TextDecoder('windows-1252').decode(bytes);
}

async function download(path, name) {
  save(await api('GET', path), name);
}

/** Has the browser save a file. */
function save(blob, name) {
  const url = URL.createObjectURL(blob);
  const a = el('a', { href: url, download: name || 'attachment' });
  document.body.append(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 10000);
}

// ---- backups, and moving to another device

/** Whether the mail has moved to another device: then it can only be read here. */
function showAway() {
  const away = !!state.status.mail.movedAway;
  $('away').hidden = !away;
  $('compose-btn').hidden = $('check-btn').hidden = away;
  $('s-move').disabled = away;
}

async function backUp(move) {
  const password = await askPassword(t(move ? 'backup.move-ask' : 'backup.ask'));
  if (password === null) return;
  await saveDraft();
  notice(t('backup.running'));
  try {
    const d = new Date();
    const day = [d.getFullYear(), d.getMonth() + 1, d.getDate()].map((n) => String(n).padStart(2, '0')).join('-');
    save(await api('POST', '/backup', { password, move }), 'tegami-' + day + '.tgbk');
    notice(t(move ? 'backup.moved' : 'backup.done'));
  } catch (e) {
    notice(e.message);
  }
  await refreshStatus();
  showAway();
  scrollTo(0, 0); // where this is said
}

async function restore(e) {
  e.preventDefault();
  const f = e.target;
  const button = f.querySelector('button');
  showError(f);
  button.disabled = true;
  button.textContent = t('restore.running');
  try {
    await api('POST', '/restore/file', f.elements.file.files[0]);
    await api('POST', '/restore', { password: f.elements.password.value });
    f.reset();
    $('restore').open = false;
    await refreshStatus();
    await openApp();
    if (state.status.mail.ready) notice(t('restore.done'));
  } catch (err) {
    showError(f, err);
  } finally {
    button.disabled = false;
    button.textContent = t('restore.do');
  }
}

// ---- sent

async function showSent(background) {
  if (!background) view('sent');
  const words = $('sent-search').value.trim();
  const turn = ++asked;
  const list = words ? await api('POST', '/sent/search' + (background ? '?background=1' : ''), { words })
    : await api('GET', '/sent' + q(background ? { background: 1 } : {}));
  if (turn !== asked) return;
  $('sent-empty').hidden = list.length > 0;
  $('sent-empty').textContent = t(words ? 'search.none' : 'sent.empty');
  $('sent-rows').replaceChildren(...list.map((s) => el('tr', { class: 'click', onclick: (e) => {
    if (e.target.closest('button')) return;
    openSent(s.id);
  } },
    el('td', { title: s.recipients.map((r) => r.address).join('\n') }, s.recipients.length > 1
      ? t('sent.more', { to: nameOf(s.to) || short(s.to), n: s.recipients.length - 1 }) : nameOf(s.to) || short(s.to)),
    el('td', null, s.subject || t('no-subject')),
    el('td', null, when(s.time)),
    el('td', { class: 'status-' + (s.delivered ? 'delivered' : s.status), title: s.error || '' },
      s.delivered ? t('state.delivered', { when: when(s.delivered) }) : withError(progress(s), s.error)),
    el('td', null, s.status === 'failed'
      ? el('button', { class: 'quiet', onclick: async () => { await api('POST', '/sent/retry', { id: s.id }); showSent(); } }, t('sent.again'))
      : s.status !== 'sending' ? null
        : el('button', { class: 'quiet', onclick: async () => {
          if (!confirm(t('sent.cancel-ask'))) return;
          await api('POST', '/sent/cancel', { id: s.id });
          showSent();
        } }, t('sent.cancel')), ' ',
    el('button', { class: 'danger', onclick: async () => {
      if (!confirm(deleteQuestion(s))) return;
      await api('POST', '/sent/delete', { id: s.id });
      showSent();
    } }, t('delete'))))));
}

/** How far a mail got, counting the copies if there are several. */
function progress(s) {
  const n = s.recipients.length;
  if (n === 1 && s.recipients[0].progress) return t('state.sending-part', s.recipients[0].progress);
  if (n === 1 || s.status === 'sent') return t('state.' + s.status);
  const of = (status) => s.recipients.filter((r) => r.status === status).length;
  return s.status === 'failed' ? t('state.some-failed', { failed: of('failed'), n })
    : t('state.some-sent', { sent: of('sent'), n });
}

function deleteQuestion(s) {
  const waiting = (s.recipients || []).filter((r) => r.status === 'waiting').length;
  return waiting ? t('sent.delete-waiting', { n: waiting }) : t('sent.delete-ask');
}

// ---- compose

/** Opens the form, empty or with what is given; or with a draft. */
function compose(prefill, answers, draft) {
  saveDraft(); // of what is there
  const f = $('compose-form');
  f.reset();
  state.draft = { id: draft ? draft.id : null, changed: 0, saved: 0, from: '', saving: Promise.resolve() };
  $('c-saved').textContent = '';
  state.answers = answers || null;
  field = 'to';
  showError(f);
  $('c-from').value = state.identity || '';
  $('c-signed').checked = !!state.identity;
  $('c-signed').disabled = !state.identity;
  if (draft) {
    const mine = !draft.identity || state.identities.some((i) => i.address === draft.identity);
    $('c-from').value = mine ? draft.identity || '' : state.identity || '';
    $('c-signed').disabled = !$('c-from').value;
    $('c-signed').checked = draft.signed && !!$('c-from').value;
  }
  if (prefill) {
    for (const [k, v] of Object.entries(prefill)) f.elements[k].value = v;
  }
  showCopies(!!(f.elements.cc.value || f.elements.bcc.value));
  showRecipients();
  view('compose');
}

// ---- drafts: what is written is saved by itself, a moment after the last key and when the form is left

const SAVE_AFTER_MS = 1500;

function unsaved() {
  return !!state.draft && state.draft.changed !== state.draft.saved;
}

/** From whom the mail being written is to go out; the page forgets the choice when it is locked. */
function writtenFrom() {
  return $('c-from').options.length ? $('c-from').value : state.draft.from;
}

function draftChanged() {
  const d = state.draft;
  if (!d) return;
  d.changed++;
  clearTimeout(d.timer);
  d.timer = setTimeout(saveDraft, SAVE_AFTER_MS);
}

/** Saves what is being written if it was changed; one after the other, or the first two would become two drafts. */
function saveDraft() {
  const d = state.draft;
  if (!unsaved()) return d ? d.saving : Promise.resolve();
  clearTimeout(d.timer);
  const e = $('compose-form').elements;
  const now = d.changed;
  const mail = { identity: writtenFrom(), signed: e.signed.checked, to: e.to.value, cc: e.cc.value, bcc: e.bcc.value,
    subject: e.subject.value, text: e.text.value, answers: state.answers };
  const say = (text) => { if (state.draft === d) $('c-saved').textContent = text; };
  d.saving = d.saving.then(async () => {
    if (d.done || now <= d.saved) return;
    if (![mail.to, mail.cc, mail.bcc, mail.subject, mail.text].some((x) => x.trim())) {
      if (d.id) await api('POST', '/drafts/delete', { id: d.id });
      d.id = null;
      say('');
    } else {
      const r = await api('POST', '/drafts', d.id ? { ...mail, id: d.id } : mail);
      d.id = r.id;
      say(t('write.saved', { when: when(r.saved) }));
    }
    d.saved = now;
    await loadDrafts();
  }).catch((err) => say(t('write.not-saved', { error: err.message })));
  return d.saving;
}

async function discardDraft() {
  const d = state.draft;
  if ((d.id || unsaved()) && !confirm(t('write.discard-ask'))) return;
  d.done = true;
  clearTimeout(d.timer);
  await d.saving;
  state.draft = null;
  $('compose-form').reset();
  if (d.id) await api('POST', '/drafts/delete', { id: d.id });
  await loadDrafts();
  await showInbox();
}

async function loadDrafts() {
  state.drafts = await api('GET', '/drafts' + q({ background: 1 }));
  $('draft-count').textContent = state.drafts.length ? '(' + state.drafts.length + ')' : '';
}

async function showDrafts() {
  view('drafts');
  await saveDraft();
  await loadDrafts();
  $('drafts-empty').hidden = state.drafts.length > 0;
  $('draft-rows').replaceChildren(...state.drafts.map((d) => {
    const to = [d.to, d.cc, d.bcc].join(' ').split(/[\s,;]+/).filter((a) => a)
      .map((a) => nameOf(a.toLowerCase().replace(/@tegami$/, '')) || short(a));
    return el('tr', { class: 'click', onclick: (e) => { if (!e.target.closest('button')) openDraft(d); } },
      el('td', null, to.join(', ') || '—'),
      el('td', null, d.subject || t('no-subject')),
      el('td', null, when(d.saved)),
      el('td', null, el('button', { class: 'danger', onclick: async () => {
        if (!confirm(t('write.discard-ask'))) return;
        await api('POST', '/drafts/delete', { id: d.id });
        if (state.draft && state.draft.id === d.id) state.draft = null;
        showDrafts();
      } }, t('delete'))));
  }));
}

function openDraft(d) {
  compose({ to: d.to, cc: d.cc, bcc: d.bcc, subject: d.subject, text: d.text }, d.answers, d);
}

function showCopies(shown) {
  $('c-copies').hidden = !shown;
  $('c-more').hidden = shown;
}

function answer(all) {
  const m = state.current;
  if (all && m.blind && !confirm(t('mail.reply-blind'))) return;
  const others = (list) => list.filter((a) => a !== m.signer && !isMine(a)).map((a) => a + '@tegami');
  const quoted = (m.text || '').split('\n').map((l) => '> ' + l).join('\n');
  compose({
    to: [m.signer + '@tegami', ...(all ? others(m.toAddresses) : [])].join(', '),
    cc: (all ? others(m.ccAddresses) : []).join(', '),
    subject: /^re:/i.test(m.subject || '') ? m.subject : 'Re: ' + (m.subject || ''),
    text: '\n\n' + quoted,
  }, { identity: state.identity, id: m.id });
}

function readFile(file) {
  return new Promise((resolve, reject) => {
    const r = new FileReader();
    r.onload = () => resolve(r.result.slice(r.result.indexOf(',') + 1));
    r.onerror = () => reject(r.error);
    r.readAsDataURL(file);
  });
}

/**
 * Says what the chosen pictures tell besides what they show. The engine knows that; here only what it
 * found is kept, by the file.
 */
async function lookAtPictures() {
  const files = [...$('c-files').files];
  const found = new Map();
  state.pictures = found;
  showPictures();
  if (files.reduce((sum, f) => sum + f.size, 0) > MAX_ATTACHMENTS) return; // it is not sent anyway
  for (const file of files) {
    const p = await api('POST', '/picture', { data: await readFile(file) });
    if (state.pictures !== found) return; // others were chosen meanwhile
    if (p.location || p.other) found.set(file, p);
    showPictures();
  }
}

function showPictures() {
  const all = [...state.pictures];
  $('c-pictures').hidden = !all.length;
  $('c-clean-row').hidden = !all.some(([, p]) => p.removable);
  $('c-found').replaceChildren(...all.map(([file, p]) => el('li', { class: p.location ? 'where' : '' },
    t(p.location ? 'write.picture-place' : 'write.picture-other', { name: file.name })
      + (p.removable ? '' : ' ' + t('write.picture-stays')))));
}

/** Whether a place goes along that the user may not know of: the box cannot take it out. */
function placesThatStay() {
  return [...state.pictures].filter(([, p]) => p.location && !p.removable).map(([file]) => file.name);
}

async function send(e) {
  e.preventDefault();
  const f = e.target;
  showError(f);
  const button = f.querySelector('button[type=submit]');
  button.disabled = true;
  const d = state.draft;
  clearTimeout(d.timer);
  try {
    // the engine has the last word; this only saves reading files that cannot go (m6.md, MAX_FRAGMENTS)
    let total = 0;
    for (const file of f.elements.files.files) total += file.size;
    if (total > MAX_ATTACHMENTS) {
      throw new Error(t('write.too-large', { limit: size(MAX_ATTACHMENTS), chosen: size(total) }));
    }
    await state.looking;
    const stay = placesThatStay();
    if (stay.length && !confirm(t('write.picture-confirm', { names: stay.join(', ') }))) return;
    const attachments = [];
    for (const file of f.elements.files.files) {
      attachments.push({ name: file.name, type: file.type || 'application/octet-stream', data: await readFile(file) });
    }
    if (!FIELDS.some((name) => addressesIn(name).length)) throw new Error(t('write.no-recipient'));
    const identity = f.elements.identity.value || null;
    await d.saving; // or it could be saved after it was sent
    await api('POST', '/send', {
      ...(d.id ? { draft: d.id } : {}),
      identity, to: addressesIn('to'), cc: addressesIn('cc'), bcc: addressesIn('bcc'), answers: state.answers,
      subject: f.elements.subject.value, text: f.elements.text.value,
      signed: !!identity && f.elements.signed.checked, attachments, clean: f.elements.clean.checked,
    });
    d.done = true;
    state.draft = null;
    f.reset();
    await loadDrafts();
    await showSent();
  } catch (err) {
    if (!d.done && unsaved()) draftChanged();
    showError(f, err);
  } finally {
    button.disabled = false;
  }
}

// ---- the language

/** Shows the page in another language; what is being written stays as it is. */
async function changeLanguage(code) {
  try {
    await setLanguage(code);
  } catch (e) {
    $('language').value = language.code;
    notice(e.message);
    return;
  }
  chosenLanguage(code);
  $('language').title = t('language');
  for (const e of document.querySelectorAll('.error')) e.textContent = '';
  if (state.status) showNode(state.status.node);
  if ($('app').hidden) return;
  notice('');
  const from = $('c-from').value;
  await loadIdentities();
  $('c-from').value = from;
  await loadContacts();
  const m = state.current;
  if (state.view === 'message' && m) await (state.currentKind === 'sent' ? openSent(m.id) : openMessage(m.id));
  else if (VIEWS[state.view]) await VIEWS[state.view]();
}

function languageChoice() {
  const all = Object.entries(language.names);
  $('language').hidden = all.length < 2;
  $('language').title = t('language');
  $('language').replaceChildren(...all.map(([code, name]) =>
    el('option', { value: code, lang: code, selected: code === language.code }, name)));
  $('language').addEventListener('change', (e) => changeLanguage(e.target.value));
}

// ---- wiring

/** What the list at the side leads to. */
const VIEWS = {
  inbox: () => showInbox(),
  drafts: () => showDrafts(),
  sent: () => showSent(),
  trash: () => showTrash(),
  contacts: () => { view('contacts'); renderContacts(); },
  identities: () => { view('identities'); renderIdentities(); },
  settings: () => showSettings(),
};

function wire() {
  $('setup-form').addEventListener('submit', async (e) => {
    e.preventDefault();
    const f = e.target;
    showError(f);
    if (f.elements.password.value !== f.elements.again.value) { showError(f, t('setup.differ')); return; }
    try {
      await api('POST', '/setup', { password: f.elements.password.value });
      f.reset();
      await refreshStatus();
      await openApp();
    } catch (err) { showError(f, err); }
  });
  $('unlock-form').addEventListener('submit', async (e) => {
    e.preventDefault();
    const f = e.target;
    showError(f);
    try {
      await api('POST', '/unlock', { password: f.elements.password.value });
      f.reset();
      await refreshStatus();
      await openApp();
    } catch (err) { showError(f, err); }
  });
  $('restore-form').addEventListener('submit', restore);
  $('s-backup').addEventListener('click', () => backUp(false));
  $('s-move').addEventListener('click', () => backUp(true));
  $('away-again').addEventListener('click', () => backUp(true));
  $('away-undo').addEventListener('click', async () => {
    if (!confirm(t('away.undo-ask'))) return;
    try {
      await api('POST', '/backup/undo');
      notice(t('away.undone'));
    } catch (e) {
      notice(e.message);
    }
    await refreshStatus();
    showAway();
  });
  $('quit').addEventListener('click', async () => {
    if (!confirm(t('quit.ask'))) return;
    await saveDraft();
    try {
      await api('POST', '/quit');
    } catch (e) {
      notice(e.message);
      return;
    }
    closed('quit.title', 'quit.text');
  });
  $('lock').addEventListener('click', async () => {
    await saveDraft();
    await api('POST', '/lock');
    state.current = null;
    screen('unlock');
  });
  $('identity').addEventListener('change', (e) => { state.identity = e.target.value; showInbox(); });
  $('compose-btn').addEventListener('click', () => compose());
  $('new-addresses-ok').addEventListener('click', async () => {
    await api('POST', '/identities/new/seen');
    $('new-addresses').hidden = true;
  });
  $('recover-open').addEventListener('click', recoverDialog);
  $('reserve-hint-ok').addEventListener('click', async () => {
    await api('POST', '/identities/reserve/hint/seen');
    $('reserve-hint').hidden = true;
  });
  $('reserve-hint-go').addEventListener('click', () => document.querySelector('.side a[data-view=identities]').click());
  $('c-close').addEventListener('click', () => showInbox());
  $('c-discard').addEventListener('click', discardDraft);
  $('compose-form').addEventListener('input', draftChanged);
  for (const b of document.querySelectorAll('.try')) b.addEventListener('click', tryOut);
  $('c-files').addEventListener('change', () => {
    state.looking = lookAtPictures().catch((err) => showError($('compose-form'), err));
  });
  $('compose-form').addEventListener('reset', () => {
    state.pictures = new Map();
    showPictures();
  });
  document.addEventListener('visibilitychange', () => { if (document.hidden) saveDraft(); });
  window.addEventListener('beforeunload', (e) => { if (unsaved()) e.preventDefault(); });
  for (const [id, show] of [['inbox-search', showInbox], ['sent-search', showSent]]) {
    let timer;
    $(id).addEventListener('input', () => { clearTimeout(timer); timer = setTimeout(() => show(), 300); });
  }
  $('c-from').addEventListener('change', (e) => { $('c-signed').checked = !!e.target.value; $('c-signed').disabled = !e.target.value; });
  $('compose-form').addEventListener('submit', send);
  for (const name of FIELDS) {
    const e = $('compose-form').elements[name];
    e.addEventListener('input', showRecipients);
    e.addEventListener('focus', () => { field = name; });
  }
  $('c-more').addEventListener('click', () => { showCopies(true); $('compose-form').elements.cc.focus(); });
  $('c-contact').addEventListener('change', (e) => { addRecipient(e.target.value); e.target.value = ''; draftChanged(); });
  $('check-btn').addEventListener('click', async () => {
    const b = $('check-btn');
    b.classList.remove('flash');
    void b.offsetWidth; // restart the animation
    b.classList.add('flash');
    b.disabled = true;
    b.textContent = t('nav.checking');
    const done = () => { b.disabled = false; b.textContent = t('nav.check'); };
    try {
      await api('POST', '/check');
    } catch (err) {
      done();
      notice(err.message);
      return;
    }
    notice(t('check.running'));
    const wait = async () => {
      let incomplete = false;
      try {
        const s = await refreshStatus();
        if (s.mail.checking) { setTimeout(wait, 3000); return; }
        incomplete = s.mail.checkIncomplete;
      } catch (err) { /* router restarting */ }
      done();
      notice(incomplete ? t('check.incomplete') : '');
      if (!$('v-inbox').hidden) showInbox();
    };
    setTimeout(wait, 2000);
  });
  $('back').addEventListener('click', () => (state.currentKind === 'sent' ? showSent()
    : state.current && state.current.trashed ? showTrash() : showInbox()));
  $('delete').addEventListener('click', async () => {
    if (state.currentKind === 'sent') {
      if (!confirm(deleteQuestion(state.current))) return;
      await api('POST', '/sent/delete', { id: state.current.id });
      showSent();
      return;
    }
    const mail = { identity: state.identity, id: state.current.id };
    if (state.current.trashed) {
      if (!confirm(t('mail.delete-ask'))) return;
      await api('POST', '/message/delete', mail);
      showTrash();
      return;
    }
    await api('POST', '/message/trash', mail);
    await showInbox();
    passing(t('trash.is-there'));
  });
  $('put-back').addEventListener('click', () => putBack(state.current.id));
  $('trash-empty').addEventListener('click', async () => {
    if (!confirm(t('trash.empty-ask'))) return;
    await api('POST', '/trash/empty', { identity: state.identity });
    showTrash();
  });
  $('mp-identity').addEventListener('change', showMailUser);
  for (const id of ['mp-user', 'mp-new-user', 'mp-new-pw']) {
    $(id + '-copy').addEventListener('click', (e) => copy(e.target, $(id).textContent, $(id)));
  }
  $('mp-form').addEventListener('submit', async (e) => {
    e.preventDefault();
    const err = e.target.querySelector('.error');
    err.textContent = '';
    try {
      const r = await api('POST', '/apppasswords', { identity: $('mp-identity').value, label: $('mp-label').value });
      const name = (state.identities.find((i) => i.address === r.identity) || {}).name || r.identity;
      $('mp-new-text').replaceChildren(...parts('programs.new', { name: el('strong', null, name) }));
      $('mp-new-user').textContent = r.identity + '@tegami';
      $('mp-new-pw').textContent = r.password;
      $('mp-new').hidden = false;
      $('mp-label').value = '';
      showMailPrograms();
    } catch (ex) {
      err.textContent = ex.message;
    }
  });
  const privacy = (key, value, done) => api('POST', '/settings', { [key]: value })
    .then(() => { notice(done); showSettings(); })
    .catch((err) => { notice(err.message); showSettings(); });
  $('s-relays').addEventListener('change', (e) => privacy('relays', e.target.value,
    t('relays.set-' + e.target.value)));
  $('s-delay-deletions').addEventListener('change', (e) => privacy('delayDeletions', e.target.checked,
    t(e.target.checked ? 'deletions.on' : 'deletions.off')));
  $('s-confirm').addEventListener('change', (e) => privacy('confirmDelivery', e.target.checked,
    t(e.target.checked ? 'confirm.on' : 'confirm.off')));
  $('s-autolock').addEventListener('change', async (e) => {
    try {
      const s = await api('POST', '/settings', { autoLockMinutes: Number(e.target.value) });
      notice(s.autoLockMinutes ? t('settings.autolock-on', { time: duration(s.autoLockMinutes) }) : t('settings.autolock-off'));
    } catch (err) {
      notice(err.message);
    }
  });
  $('s-keep-sent').addEventListener('change', async (e) => {
    const keep = e.target.checked;
    const forgetOld = !keep && confirm(t('settings.keep-sent-ask'));
    try {
      await api('POST', '/settings', { keepSentContent: keep, forgetOld });
      notice(t(keep ? 'settings.keep-sent-on' : forgetOld ? 'settings.keep-sent-forgot' : 'settings.keep-sent-off'));
    } catch (err) {
      e.target.checked = !keep;
      notice(err.message);
    }
  });
  $('reply').addEventListener('click', () => answer(false));
  $('reply-all').addEventListener('click', () => answer(true));
  $('add-sender').addEventListener('click', async () => {
    const m = state.current;
    // no name taken from the From header: anyone can write any name there
    const name = prompt(t('mail.name-ask', { address: m.signer }), '');
    if (name === null) return;
    await api('POST', '/contacts', { name, address: m.signer });
    await loadContacts();
    $('add-sender').hidden = true;
  });
  $('block').addEventListener('click', async () => {
    if (await block(state.current.signer, !isBlocked(state.current.signer))) showBlock();
  });
  $('contact-form').addEventListener('submit', async (e) => {
    e.preventDefault();
    const f = e.target;
    showError(f);
    try {
      await api('POST', '/contacts', { name: f.elements.name.value, address: f.elements.address.value });
      f.reset();
      await loadContacts();
      renderContacts();
    } catch (err) { showError(f, err); }
  });
  $('identity-form').addEventListener('submit', async (e) => {
    e.preventDefault();
    const f = e.target;
    showError(f);
    try {
      const i = await api('POST', '/identities', { name: f.elements.name.value });
      f.reset();
      state.identity = i.address;
      await loadIdentities();
      renderIdentities();
      notice('');
    } catch (err) { showError(f, err); }
  });
  for (const a of document.querySelectorAll('.side a')) {
    a.addEventListener('click', (e) => {
      e.preventDefault();
      VIEWS[a.dataset.view]();
    });
  }
  // keep the node status and the inbox fresh
  setInterval(async () => {
    try {
      const s = await refreshStatus();
      if (!$('app').hidden && !s.mail.unlocked) screen('unlock');
      if (!$('v-inbox').hidden && s.mail.ready && state.identity) showInbox(true);
      if (!$('v-trash').hidden && s.mail.ready && state.identity) showTrash(true);
      if (!$('v-sent').hidden && s.mail.ready && !$('sent-rows').contains(document.activeElement)) showSent(true);
    } catch (e) {
      if (e.status === 403 && $('closed').hidden) pageClosed();
      // otherwise the router is restarting
    }
  }, 30000);
}

startLanguage().then(() => {
  languageChoice();
  wire();
  window.addEventListener('hashchange', () => { if (location.hash.startsWith('#open=')) start(); });
  return start();
}).catch((e) => { $('loading').textContent = e.message; });
