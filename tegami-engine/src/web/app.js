// I2P-Tegami web interface. Copyright (C) 2026 Masayuki Hatta. GPL-3.0-or-later.
//
// Plain DOM, no libraries. Text from mail is only ever set with textContent;
// attachments are downloaded, never displayed.
'use strict';

const $ = (id) => document.getElementById(id);
/** About what fits in MAX_FRAGMENTS (3000) fragments once Base64-encoded and compressed. */
const MAX_ATTACHMENTS = 18 * 1024 * 1024;
const state = { token: null, status: null, identities: [], identity: null, contacts: [], blocked: [], current: null,
  /** The message that the mail being written answers. */ answers: null };

// ---- API

async function api(method, path, body) {
  const headers = {};
  if (state.token) headers['X-Tegami-Token'] = state.token;
  const opts = { method, headers, credentials: 'same-origin' };
  // the servlet takes only JSON for POST (so that a plain form from another site cannot post)
  if (method === 'POST' && body === undefined) body = {};
  if (body !== undefined) {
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
    const e = new Error(j.error || ('HTTP ' + r.status));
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

function closed(title, text) {
  kept(null);
  state.token = null;
  $('closed-title').textContent = title;
  $('closed-text').textContent = text;
  screen('closed');
}

function pageClosed() {
  closed('This page is closed', 'Only the page opened last works. Start tegami-mail again to open a new one; '
    + 'your mail is not affected.');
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
    ? d.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })
    : d.toLocaleDateString() + ' ' + d.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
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
 * being written stays: the lock can come while someone is writing.
 */
function wipe() {
  state.current = null;
  state.contacts = [];
  state.identities = [];
  for (const i of ['m-subject', 'm-from', 'm-signer', 'm-to', 'm-cc', 'm-bcc', 'm-date', 'm-atts', 'm-text', 'm-poses', 'inbox-rows', 'sent-rows',
    'contact-rows', 'contact-list', 'identity-list', 'mp-rows', 'mp-user', 'mp-new-for', 'mp-new-user', 'mp-new-pw',
    'qr-name', 'qr', 'qr-address', 'unread', 'new-address-list', 'notice', 'identity', 'c-from', 'c-contact',
    'c-to-names', 'c-cc-names', 'c-bcc-names']) $(i).replaceChildren();
  $('mp-new').hidden = true;
  $('notice').hidden = true;
  $('new-addresses').hidden = true;
  for (const d of document.querySelectorAll('dialog[open]')) d.close();
}

function view(name) {
  for (const v of document.querySelectorAll('.view')) v.hidden = v.id !== 'v-' + name;
  for (const a of document.querySelectorAll('.side a')) a.classList.toggle('active', a.dataset.view === name);
}

async function refreshStatus() {
  const s = await api('GET', '/status');
  if (s.token) state.token = s.token;
  state.status = s;
  const n = $('node');
  n.className = 'pill';
  if (s.node.state === 'running') {
    n.textContent = 'I2P: ' + s.node.peers + (s.node.peers === 1 ? ' peer' : ' peers');
    n.classList.add(s.node.peers > 0 ? 'ok' : 'warn');
    n.title = 'This node: ' + s.node.destination;
  } else if (s.node.state === 'failed') {
    n.textContent = 'I2P: not connected';
    n.classList.add('bad');
    n.title = s.node.error || '';
  } else {
    n.textContent = 'I2P: connecting…';
    n.classList.add('warn');
  }
  return s;
}

async function start() {
  let s;
  try {
    await enter();
  } catch (e) {
    closed('This address no longer works', 'It opens one page, within ten minutes. Start tegami-mail again to open '
      + 'a new one. If this was the first time you opened it, another user or program on this computer may have '
      + 'used it before you; it has been shut out.');
    return;
  }
  try {
    s = await refreshStatus();
  } catch (e) {
    if (e.status === 403) {
      pageClosed();
      return;
    }
    $('loading').textContent = 'Tegami is not running: ' + e.message;
    return;
  }
  if (!s.mail.initialized) screen('setup');
  else if (!s.mail.unlocked) screen('unlock');
  else await openApp();
}

async function openApp() {
  screen('app');
  if (!state.status.mail.ready) {
    notice(state.standalone && state.status.node.state === 'failed'
      ? 'No I2P router can be reached on this computer. Start i2pd or I2P, and turn on I2CP in it (in i2pd.conf: '
        + 'enabled = true under [i2cp]). Tegami tries again every minute.'
      : 'Connecting to I2P… mail works once the node is running.');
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
  if (state.identities.length === 0) {
    view('identities');
    renderIdentities();
    notice('Make an identity first: it is the address you send and receive mail with.');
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
  el('option', { value: '' }, 'Anonymous'));
}

// copies a text and says so on the button; where the browser gives a page no
// clipboard (not on 127.0.0.1 or https), selects the text to copy by hand
async function copy(button, text, shown) {
  const label = button.dataset.label || button.textContent;
  button.dataset.label = label;
  try {
    await navigator.clipboard.writeText(text);
    button.textContent = 'Copied';
  } catch (e) {
    getSelection().selectAllChildren(shown);
    button.textContent = 'Press Ctrl+C';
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
        copy(e.target, i.mailAddress, e.target.closest('.ident-card').querySelector('.addr')) }, 'Copy address'),
      el('button', { class: 'quiet', onclick: () => showQr(i) }, 'QR code'),
      el('span', { class: 'muted' }, i.published ? 'Key bundle published ' + when(i.published) : 'Key bundle not published yet'),
      el('span', { class: 'spacer' }),
      el('button', { class: 'quiet', onclick: async () => {
        await api('POST', '/identities/publish', { identity: i.address });
        notice('Publishing the key bundle of ' + i.name + ' again.');
      } }, 'Publish again'),
      el('button', { class: 'quiet', onclick: () => renameIdentity(i) }, 'Rename'),
      el('button', { class: 'danger', onclick: () => deleteIdentity(i) }, 'Delete')),
    unwantedOf(i))));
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
    el('summary', null, 'Unwanted mail'),
    el('label', { class: 'check' },
      el('input', { type: 'checkbox', checked: i.anonymous, onchange: (e) => set({ anonymous: e.target.checked },
        e.target.checked ? i.name + ' takes anonymous mail.' : 'Anonymous mail to ' + i.name + ' is deleted when it arrives.') }),
      ' Take anonymous mail'),
    el('p', { class: 'muted' }, 'When this is off, mail that is not signed is deleted when it arrives, and you do not see it. '
      + 'The sender is not told.'),
    el('label', null, 'Work asked of strangers ',
      el('select', { onchange: (e) => set({ work: Number(e.target.value) },
        'The change is being published. Until all senders know of it, for a day or two, mail with less work still arrives.') },
      ...[[16, 'usual'], [18, '4 times as much'], [20, '16 times as much']].map(([bits, text]) =>
        el('option', { value: String(bits), selected: bits === i.work }, text)))),
    el('p', { class: 'muted' }, 'A sender\'s computer has to solve a puzzle for each piece of a mail, so that sending '
      + 'masses of it is costly. Ask for more if you get much junk; but an honest stranger then waits longer, too, '
      + 'above all with a phone or attachments. It does not concern those you have answered.'));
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
  const ns = 'http://www.w3.org/2000/svg';
  const svg = document.createElementNS(ns, 'svg');
  svg.setAttribute('viewBox', '0 0 ' + rows.length + ' ' + rows.length);
  svg.setAttribute('shape-rendering', 'crispEdges');
  svg.setAttribute('role', 'img');
  svg.setAttribute('aria-label', 'QR code of ' + i.mailAddress);
  const path = document.createElementNS(ns, 'path');
  path.setAttribute('fill', '#2b2622');
  path.setAttribute('d', rows.map((r, y) => [...r].map((c, x) => (c === '1' ? 'M' + x + ' ' + y + 'h1v1h-1z' : ''))
    .join('')).join(''));
  svg.append(path);
  $('qr').replaceChildren(svg);
  $('qr-name').textContent = i.name;
  $('qr-address').textContent = i.mailAddress;
  $('qr-dialog').showModal();
}

async function renameIdentity(i) {
  const name = prompt('New name for ' + i.name + '. The address stays the same; the name shows here and in '
    + 'the From of mail you send from now on.', i.name);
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
  const typed = prompt('Delete ' + i.name + ' (' + i.mailAddress + ') from this computer?\n\n'
    + 'Its keys and the mail it received are erased, and the address can never be used again. '
    + 'Its key bundle stays on the network until it expires (up to 30 days): mail sent to it '
    + 'until then cannot be read by anyone. Mail you sent from it stays under Sent.\n\n'
    + 'Type the name of the identity to delete it:');
  if (typed === null) return;
  if (typed.trim() !== i.name) {
    notice('The name did not match; nothing was deleted.');
    return;
  }
  const password = await askPassword('Your Tegami password, to delete ' + i.name + ':');
  if (password === null) return;
  try {
    await api('POST', '/identities/delete', { identity: i.address, password });
  } catch (e) {
    notice(e.message);
    return;
  }
  notice(i.name + ' was deleted.');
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
  $('c-contact').replaceChildren(el('option', { value: '' }, 'Choose…'),
    ...[...writable].sort((a, b) => a.name.localeCompare(b.name)).map((c) =>
      // two contacts may have the same name
      el('option', { value: c.address + '@tegami', title: c.address }, c.name + ' (' + short(c.address) + ')')));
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
      ? names.map((a) => (nameOf(a) || 'not in your contacts') + (isBlocked(a) ? ' (blocked: you will not see an answer)' : ''))
        .join(', ') : '';
  }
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
  if (blocked && !confirm('Block ' + who + '?\n\nMail from this address is deleted when it arrives, for all your '
    + 'identities, and you do not see it. The sender is not told. What you have already stays.\n\n'
    + 'Anyone can make another address and write from that.')) return false;
  try {
    state.blocked = await api('POST', '/blocked', { address, blocked });
  } catch (e) {
    notice(e.message);
    return false;
  }
  notice(blocked ? who + ' is blocked. You can undo this under Settings.' : who + ' is no longer blocked.');
  return true;
}

function renderContacts() {
  $('contact-rows').replaceChildren(...state.contacts.map((c) => el('tr', null,
    el('td', null, c.name, c.old ? el('div', { class: 'muted', title: 'Nothing can be sent to it. Ask for the new one.' }, 'Old address, not usable') : null,
      isBlocked(c.address) ? el('div', { class: 'muted' }, 'Blocked') : null),
    el('td', { class: 'addr', title: c.address }, c.address),
    el('td', null, c.old ? null : el('button', { class: 'quiet', onclick: () => compose({ to: c.address + '@tegami' }) }, 'Write'),
      ' ', el('button', { class: 'danger', onclick: async () => {
        if (!confirm('Remove ' + c.name + '?')) return;
        state.contacts = await api('POST', '/contacts/delete', { address: c.address });
        await loadContacts();
        renderContacts();
      } }, 'Remove')))));
}

// ---- inbox and messages

async function showInbox(background) {
  view('inbox');
  if (!state.identity) return;
  // a refresh by the page itself says so, and does not keep the store from locking when idle
  const list = await api('GET', '/messages' + q(background
    ? { identity: state.identity, background: 1 } : { identity: state.identity }));
  const unread = list.filter((m) => !m.seen).length;
  $('unread').textContent = unread ? '(' + unread + ')' : '';
  $('inbox-empty').hidden = list.length > 0;
  $('inbox-rows').replaceChildren(...list.map((m) => {
    // only the signature says who sent it: the From header is whatever the sender wrote
    const from = m.signer ? (nameOf(m.signer) || 'Unknown sender ' + short(m.signer)) : 'Anonymous';
    return el('tr', { class: 'click' + (m.seen ? '' : ' unread'), onclick: () => openMessage(m.id) },
      el('td', { title: m.signer ? m.signer + (m.from ? ' — header: ' + m.from : '') : '' }, from),
      el('td', null, (m.subject || '(no subject)') + (m.attachments ? '  📎' : '')),
      el('td', null, when(m.received)));
  }));
}

async function openMessage(id) {
  const m = await api('GET', '/message' + q({ identity: state.identity, id }));
  state.current = m;
  state.currentKind = 'inbox';
  view('message');
  $('m-notkept').hidden = true;
  $('m-subject').textContent = m.subject || '(no subject)';
  $('m-from').textContent = m.signer
    ? (nameOf(m.signer) || 'Not in your contacts') + ' — ' + m.signer + (m.oldSigner ? '  (old address, cannot be written to)' : '')
    : 'Anonymous (not signed)';
  $('m-signer-label').textContent = 'From header';
  $('m-signer').textContent = (m.from || '—') + (m.signer && m.from && !headerMatches(m.from, m.signer)
    ? '  ⚠ not the address that signed this mail' : '');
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
  $('m-poses').textContent = posed ? 'The sender goes by the name of ' + posed.name + ', who is in your contacts, but wrote from '
    + 'another address. It may be someone else. Ask ' + posed.name + ' in another way whether this address is theirs.' : '';
  $('m-date').textContent = m.date || when(m.received);
  $('m-text').textContent = m.text;
  $('m-atts').replaceChildren(...m.attachments.map((a) => el('li', null,
    el('button', { class: 'quiet', onclick: () => download('/attachment' + q({ identity: state.identity, id, index: a.index }), a.name) },
      '⬇ ' + a.name + ' (' + size(a.size) + ')'))));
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
  $('block').textContent = m.signer && isBlocked(m.signer) ? 'Unblock sender' : 'Block sender';
}

/** Fills To, Cc or Bcc of the message shown: addresses with their names, or the text if there are none. */
function people(kind, addresses, text) {
  const rows = addresses.map((a) => {
    const r = typeof a === 'string' ? { address: a } : a;
    return el('div', null, (nameOf(r.address) ? nameOf(r.address) + ' — ' : '') + r.address,
      r.state ? el('span', { class: 'status-' + r.look }, '  ' + r.state) : null);
  });
  $('m-' + kind).replaceChildren(...rows);
  if (!rows.length) $('m-' + kind).textContent = text || '';
  if (kind !== 'to') $('m-' + kind).hidden = $('m-' + kind + '-label').hidden = !rows.length && !text;
}

/** How far the copy for one recipient got. */
function stateOf(r) {
  if (r.delivered) return 'delivered ' + when(r.delivered);
  if (r.status === 'waiting') return r.due > Date.now() ? 'goes out ' + when(r.due) : 'waiting';
  return r.status + (r.error ? ': ' + r.error : '');
}

async function openSent(id) {
  const m = await api('GET', '/sent/message' + q({ id }));
  state.current = m;
  state.currentKind = 'sent';
  view('message');
  const fromId = state.identities.find((i) => i.address === m.from);
  $('m-subject').textContent = m.subject || '(no subject)';
  $('m-from').textContent = m.from ? (fromId ? fromId.name + ' — ' : '') + m.from : 'Anonymous';
  $('m-signer-label').textContent = 'Signed';
  $('m-signer').textContent = m.signed ? 'Yes' : 'No';
  for (const kind of FIELDS) {
    people(kind, m.recipients.filter((r) => r.kind === kind).map((r) =>
      ({ address: r.address, state: stateOf(r), look: r.delivered ? 'delivered' : r.status })), kind === 'to' ? '—' : '');
  }
  $('m-blind').hidden = true;
  $('m-poses').hidden = true;
  $('m-date').textContent = m.date || when(m.time);
  $('m-notkept').hidden = m.kept;
  $('m-text').textContent = m.kept ? m.text : '';
  $('m-atts').replaceChildren(...(m.kept ? m.attachments : []).map((a) => el('li', null,
    el('button', { class: 'quiet', onclick: () => download('/sent/attachment' + q({ id, index: a.index }), a.name) },
      '⬇ ' + a.name + ' (' + size(a.size) + ')'))));
  $('reply').hidden = true;
  $('reply-all').hidden = true;
  $('add-sender').hidden = true;
  $('block').hidden = true;
}

// ---- settings

async function showSettings() {
  view('settings');
  const s = await api('GET', '/settings');
  $('s-keep-sent').checked = s.keepSentContent;
  $('s-autolock').value = String(s.autoLockMinutes);
  $('s-relays').value = s.relays;
  $('s-delay-deletions').checked = s.delayDeletions;
  $('s-confirm').checked = s.confirmDelivery;
  const status = await refreshStatus();
  $('s-version').textContent = 'I2P-Tegami ' + status.version;
  const r = status.relays;
  $('s-relays-status').textContent = r.mode === 'off' ? 'Relays are off.'
    : (r.inUse ? 'In use: ' : 'Not in use yet: ') + r.known + ' relays known, ' + r.needed + ' needed.'
      + (r.relaying ? ' This router relays for others too.' : '');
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
    } }, 'Unblock')))));
}

async function showMailPrograms() {
  const m = await api('GET', '/mailservers');
  const rows = [];
  const pair = (k, v) => [el('dt', null, k), el('dd', null, v)];
  if (m.error) rows.push(...pair('Problem', m.error));
  rows.push(...pair('IMAP (reading)', m.imapPort ? '127.0.0.1, port ' + m.imapPort + ', STARTTLS' : 'off'));
  rows.push(...pair('SMTP (sending)', m.smtpPort ? '127.0.0.1, port ' + m.smtpPort + ', STARTTLS' : 'off'));
  if (m.fingerprint) rows.push(...pair('Certificate', m.fingerprint));
  $('mp-servers').replaceChildren(...rows);
  const name = (a) => (state.identities.find((i) => i.address === a) || {}).name || short(a);
  const list = await api('GET', '/apppasswords');
  $('mp-rows').replaceChildren(...list.map((p) => el('tr', null,
    el('td', null, name(p.identity)),
    el('td', null, p.label || '—'),
    el('td', null, when(p.created)),
    el('td', null, el('button', { class: 'danger', onclick: async () => {
      if (!confirm('Withdraw this application password? Mail programs using it can no longer log in.')) return;
      await api('POST', '/apppasswords/delete', { id: p.id });
      showMailPrograms();
    } }, 'Withdraw')))));
  const chosen = $('mp-identity').value || state.identity;
  $('mp-identity').replaceChildren(...state.identities.map((i) =>
    el('option', { value: i.address, selected: i.address === chosen }, i.name + ' (' + short(i.address) + ')')));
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
  return n < 1024 ? n + ' B' : n < 1048576 ? (n / 1024).toFixed(1) + ' KiB' : (n / 1048576).toFixed(1) + ' MiB';
}

async function download(path, name) {
  const blob = await api('GET', path);
  const url = URL.createObjectURL(blob);
  const a = el('a', { href: url, download: name || 'attachment' });
  document.body.append(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 10000);
}

// ---- sent

async function showSent() {
  view('sent');
  const list = await api('GET', '/sent');
  $('sent-empty').hidden = list.length > 0;
  $('sent-rows').replaceChildren(...list.map((s) => el('tr', { class: 'click', onclick: (e) => {
    if (e.target.closest('button')) return;
    openSent(s.id);
  } },
    el('td', { title: s.recipients.map((r) => r.address).join('\n') }, (nameOf(s.to) || short(s.to))
      + (s.recipients.length > 1 ? ' + ' + (s.recipients.length - 1) : '')),
    el('td', null, s.subject || '(no subject)'),
    el('td', null, when(s.time)),
    el('td', { class: 'status-' + (s.delivered ? 'delivered' : s.status), title: s.error || '' },
      s.delivered ? 'delivered ' + when(s.delivered) : progress(s) + (s.error ? ': ' + s.error : '')),
    el('td', null, s.status === 'failed'
      ? el('button', { class: 'quiet', onclick: async () => { await api('POST', '/sent/retry', { id: s.id }); showSent(); } }, 'Send again')
      : null, ' ',
    el('button', { class: 'danger', onclick: async () => {
      if (!confirm(deleteQuestion(s))) return;
      await api('POST', '/sent/delete', { id: s.id });
      showSent();
    } }, 'Delete')))));
}

/** How far a mail got, counting the copies if there are several. */
function progress(s) {
  const n = s.recipients.length;
  if (n === 1 || s.status === 'sent') return s.status;
  const of = (status) => s.recipients.filter((r) => r.status === status).length;
  return s.status === 'failed' ? of('failed') + ' of ' + n + ' failed' : 'sending, ' + of('sent') + ' of ' + n + ' sent';
}

function deleteQuestion(s) {
  const waiting = (s.recipients || []).filter((r) => r.status === 'waiting').length;
  return waiting ? 'Delete this mail? The copies for ' + waiting + ' of its recipients have not gone out yet, and will not.'
    : 'Delete this copy?';
}

// ---- compose

function compose(prefill, answers) {
  const f = $('compose-form');
  f.reset();
  state.answers = answers || null;
  field = 'to';
  showError(f);
  $('c-from').value = state.identity || '';
  $('c-signed').checked = !!state.identity;
  $('c-signed').disabled = !state.identity;
  if (prefill) {
    for (const [k, v] of Object.entries(prefill)) f.elements[k].value = v;
  }
  showCopies(!!(f.elements.cc.value || f.elements.bcc.value));
  showRecipients();
  view('compose');
}

function showCopies(shown) {
  $('c-copies').hidden = !shown;
  $('c-more').hidden = shown;
}

function answer(all) {
  const m = state.current;
  if (all && m.blind && !confirm('This mail came to you as a blind copy. If you reply to all, the others learn that '
    + 'you got it. Go on?')) return;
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

async function send(e) {
  e.preventDefault();
  const f = e.target;
  showError(f);
  const button = f.querySelector('button[type=submit]');
  button.disabled = true;
  try {
    // the engine has the last word; this only saves reading files that cannot go (m6.md, MAX_FRAGMENTS)
    let total = 0;
    for (const file of f.elements.files.files) total += file.size;
    if (total > MAX_ATTACHMENTS) {
      throw new Error('Attachments are limited to about ' + (MAX_ATTACHMENTS >> 20) + ' MiB in total ('
        + size(total) + ' chosen).');
    }
    const attachments = [];
    for (const file of f.elements.files.files) {
      attachments.push({ name: file.name, type: file.type || 'application/octet-stream', data: await readFile(file) });
    }
    if (!FIELDS.some((name) => addressesIn(name).length)) throw new Error('Whom is it for? Fill in To.');
    const identity = f.elements.identity.value || null;
    await api('POST', '/send', {
      identity, to: addressesIn('to'), cc: addressesIn('cc'), bcc: addressesIn('bcc'), answers: state.answers,
      subject: f.elements.subject.value, text: f.elements.text.value,
      signed: !!identity && f.elements.signed.checked, attachments,
    });
    await showSent();
  } catch (err) {
    showError(f, err);
  } finally {
    button.disabled = false;
  }
}

// ---- wiring

function wire() {
  $('setup-form').addEventListener('submit', async (e) => {
    e.preventDefault();
    const f = e.target;
    showError(f);
    if (f.elements.password.value !== f.elements.again.value) { showError(f, 'The passwords differ.'); return; }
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
  $('quit').addEventListener('click', async () => {
    if (!confirm('Stop Tegami? It gets no mail until you start it again.')) return;
    try {
      await api('POST', '/quit');
    } catch (e) {
      notice(e.message);
      return;
    }
    closed('Tegami has stopped', 'You can close this page.');
  });
  $('lock').addEventListener('click', async () => {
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
  $('c-cancel').addEventListener('click', () => showInbox());
  $('c-from').addEventListener('change', (e) => { $('c-signed').checked = !!e.target.value; $('c-signed').disabled = !e.target.value; });
  $('compose-form').addEventListener('submit', send);
  for (const name of FIELDS) {
    const e = $('compose-form').elements[name];
    e.addEventListener('input', showRecipients);
    e.addEventListener('focus', () => { field = name; });
  }
  $('c-more').addEventListener('click', () => { showCopies(true); $('compose-form').elements.cc.focus(); });
  $('c-contact').addEventListener('change', (e) => { addRecipient(e.target.value); e.target.value = ''; });
  $('check-btn').addEventListener('click', async () => {
    const b = $('check-btn');
    b.classList.remove('flash');
    void b.offsetWidth; // restart the animation
    b.classList.add('flash');
    b.disabled = true;
    b.textContent = 'Checking…';
    const done = () => { b.disabled = false; b.textContent = 'Check now'; };
    try {
      await api('POST', '/check');
    } catch (err) {
      done();
      notice(err.message);
      return;
    }
    notice('Checking for new mail…');
    const wait = async () => {
      let incomplete = false;
      try {
        const s = await refreshStatus();
        if (s.mail.checking) { setTimeout(wait, 3000); return; }
        incomplete = s.mail.checkIncomplete;
      } catch (err) { /* router restarting */ }
      done();
      notice(incomplete ? 'Not every mailbox could be read, so there may be more mail. Try again in a moment.' : '');
      if (!$('v-inbox').hidden) showInbox();
    };
    setTimeout(wait, 2000);
  });
  $('back').addEventListener('click', () => (state.currentKind === 'sent' ? showSent() : showInbox()));
  $('delete').addEventListener('click', async () => {
    if (state.currentKind === 'sent') {
      if (!confirm(deleteQuestion(state.current))) return;
      await api('POST', '/sent/delete', { id: state.current.id });
      showSent();
      return;
    }
    if (!confirm('Delete this mail from this computer?')) return;
    await api('POST', '/message/delete', { identity: state.identity, id: state.current.id });
    showInbox();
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
      $('mp-new-for').textContent = (state.identities.find((i) => i.address === r.identity) || {}).name || r.identity;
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
    { auto: 'Mail goes through relays when enough are known.', always: 'Mail goes through relays only.',
      off: 'Mail goes directly from this router.' }[e.target.value]));
  $('s-delay-deletions').addEventListener('change', (e) => privacy('delayDeletions', e.target.checked,
    e.target.checked ? 'Deletions wait up to six hours.' : 'Mail read is deleted from the network at once.'));
  $('s-confirm').addEventListener('change', (e) => privacy('confirmDelivery', e.target.checked,
    e.target.checked ? 'Mail you send from now on shows when it is delivered.' : 'Delivery is no longer asked about.'));
  $('s-autolock').addEventListener('change', async (e) => {
    try {
      const s = await api('POST', '/settings', { autoLockMinutes: Number(e.target.value) });
      notice(s.autoLockMinutes ? 'Tegami locks itself after ' + s.autoLockMinutes + ' minutes without use.'
        : 'Tegami stays unlocked until you lock it or it stops.');
    } catch (err) {
      notice(err.message);
    }
  });
  $('s-keep-sent').addEventListener('change', async (e) => {
    const keep = e.target.checked;
    const forgetOld = !keep && confirm('Also remove the content of the mail already sent?');
    try {
      await api('POST', '/settings', { keepSentContent: keep, forgetOld });
      notice(keep ? 'The content of sent mail will be kept.'
        : 'Sent mail will keep only its recipient, subject and time' + (forgetOld ? '; removed from earlier mail too.' : '.'));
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
    const name = prompt('Name for ' + m.signer + '\n\nThis is the address that signed the mail. '
      + 'Give it a name only if you know whose it is.', '');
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
      const v = a.dataset.view;
      if (v === 'inbox') showInbox();
      else if (v === 'sent') showSent();
      else if (v === 'contacts') { view('contacts'); renderContacts(); }
      else if (v === 'identities') { view('identities'); renderIdentities(); }
      else if (v === 'settings') showSettings();
    });
  }
  // keep the node status and the inbox fresh
  setInterval(async () => {
    try {
      const s = await refreshStatus();
      if (!$('app').hidden && !s.mail.unlocked) screen('unlock');
      if (!$('v-inbox').hidden && s.mail.ready && state.identity) showInbox(true);
    } catch (e) {
      if (e.status === 403 && $('closed').hidden) pageClosed();
      // otherwise the router is restarting
    }
  }, 30000);
}

wire();
window.addEventListener('hashchange', () => { if (location.hash.startsWith('#open=')) start(); });
start();
