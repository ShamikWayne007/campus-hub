/**
 * Campus Hub data source (Google Apps Script, runs as the owner).
 *
 * PRIVACY: this script can hand out ONLY:
 *   1. the timetable sheet below,
 *   2. the mess-menu sheet below,
 *   3. mails whose sender is EXACTLY one of SENDERS (plus PDFs attached to those mails).
 * Nothing else in the owner's Drive or Gmail can be requested, whatever URL or parameters are sent.
 * Friends' personal choices (subjects, leaves) never reach this script: they stay in each browser.
 */

const SCHEDULE_FILE_ID = '1idW8CA5j53cE-z41DBHUQ1FZPXDOR1fl';
const FOOD_FILE_ID     = '1wqSZaxIO1eIitBvrwXwQSyALZ2AimF2Ew1lr1onXVac';
const SCHEDULE_FEED_URL = 'https://class-schedule-b86.pages.dev/data.json';   // live Term VI timetable + remarks
const SENDERS = [
  'niteesh.k@iimtrichy.ac.in', 'geetha.r@iimtrichy.ac.in', 'kaninika.g@iimtrichy.ac.in', 'yashvi.k@iimtrichy.ac.in',
  'akhil.b@iimtrichy.ac.in', 'chakravardhan.p@iimtrichy.ac.in', 'sakshi.t@iimtrichy.ac.in', 'himanshu.g@iimtrichy.ac.in'
];
const MAIL_DAYS = 180;      // how far back to look
const MAIL_MAX = 60;        // most recent N mails from the senders

/* ---------- entry points ---------- */
function doGet(e) {
  if (e && e.parameter && e.parameter.src) {   // the app page itself, for hosting on GitHub Pages (no secrets in it)
    const url = 'https://script.google.com/macros/s/AKfycbyGsf-U65UAVsrBwZEqJz_n3JqqulduFelRZqxacNC2xLRwSNRc5IdEhDqt0bTTXocrSA/exec';
    const page = HtmlService.createHtmlOutputFromFile('index').getContent().replace('API_URL:""', 'API_URL:"' + url + '"');
    return ContentService.createTextOutput(page).setMimeType(ContentService.MimeType.TEXT);
  }
  if (e && e.parameter && e.parameter.action) {
    const out = api(e.parameter.action, e.parameter.p || '{}');
    return ContentService.createTextOutput(out).setMimeType(ContentService.MimeType.JSON);
  }
  return HtmlService.createHtmlOutputFromFile('index')
    .setTitle('Campus Hub')
    .addMetaTag('viewport', 'width=device-width, initial-scale=1')
    .setXFrameOptionsMode(HtmlService.XFrameOptionsMode.ALLOWALL);
}

function api(action, payloadJson) {
  try {
    const p = JSON.parse(payloadJson || '{}');
    switch (action) {
      case 'file': return JSON.stringify(getFile(p.kind, p.modified));
      case 'mail': return JSON.stringify(getMail(p.known || []));
      case 'att':  return JSON.stringify(getAttachment(String(p.id || ''), String(p.att || '')));
      default: throw new Error('Unknown action');
    }
  } catch (err) {
    return JSON.stringify({ error: String(err.message || err) });
  }
}

/* ---------- Google REST helper (GET only, fixed endpoints) ---------- */
function g(url, binary) {
  const r = UrlFetchApp.fetch(url, { headers: { Authorization: 'Bearer ' + ScriptApp.getOAuthToken() }, muteHttpExceptions: true });
  if (r.getResponseCode() >= 400) {
    let m = 'Google error ' + r.getResponseCode();
    try { m = JSON.parse(r.getContentText()).error.message || m; } catch (e) {}
    throw new Error(m);
  }
  return binary ? r.getContent() : JSON.parse(r.getContentText());
}

/* ---------- sheets ---------- */
function getFile(kind, knownModified) {
  if (kind === 'sched') {
    const r = UrlFetchApp.fetch(SCHEDULE_FEED_URL + '?v=' + Date.now(), { muteHttpExceptions: true });
    if (r.getResponseCode() >= 400) throw new Error('Timetable feed returned ' + r.getResponseCode());
    const j = JSON.parse(r.getContentText());
    const name = (j.term || 'Term') + ' timetable';
    if (knownModified && knownModified === j.generated) return { name: name, modified: j.generated, unchanged: true };
    return { name: name, modified: j.generated, json: j };
  }
  const id = kind === 'sched' ? SCHEDULE_FILE_ID : kind === 'food' ? FOOD_FILE_ID : null;
  if (!id) throw new Error('Unknown file');
  const base = 'https://www.googleapis.com/drive/v3/files/' + id;
  const meta = g(base + '?fields=name,mimeType,modifiedTime,capabilities(canDownload)&supportsAllDrives=true');
  if (knownModified && knownModified === meta.modifiedTime) return { name: meta.name, modified: meta.modifiedTime, unchanged: true };
  if (meta.capabilities && meta.capabilities.canDownload === false) throw new Error('The owner of "' + meta.name + '" has turned off download/copy for viewers, so it cannot be read automatically. Ask the owner to allow viewers to download, or to share it as a Google Sheet.');
  const bytes = meta.mimeType === 'application/vnd.google-apps.spreadsheet'
    ? g(base + '/export?mimeType=' + encodeURIComponent('application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'), true)
    : g(base + '?alt=media&supportsAllDrives=true', true);
  const out = { name: meta.name, modified: meta.modifiedTime, b64: Utilities.base64Encode(bytes) };
  if (kind === 'food') { try { out.colors = sheetColors(id); } catch (e) { out.colorErr = String(e.message || e); } }
  return out;
}

/* ---------- placement mail ---------- */
const GM = 'https://gmail.googleapis.com/gmail/v1/users/me/messages';
const senderOf = from => String(((String(from).match(/<([^>]+)>/) || [])[1]) || from).trim().toLowerCase();

function getMail(known) {
  const q = 'from:(' + SENDERS.join(' OR ') + ') newer_than:' + MAIL_DAYS + 'd';
  const list = g(GM + '?maxResults=' + MAIL_MAX + '&q=' + encodeURIComponent(q));
  const ids = (list.messages || []).map(m => m.id);
  const knownSet = {}; known.forEach(k => knownSet[k] = 1);
  const cache = CacheService.getScriptCache();
  const items = [], okIds = [];
  ids.forEach(id => {
    let item = null;
    const c = cache.get('m_' + id);
    if (c) item = JSON.parse(c);
    else {
      item = readMessage(id);
      try { cache.put('m_' + id, JSON.stringify(item), 21600); } catch (e) {}
    }
    if (!item.ok) return;              // not from an allowed sender: never returned
    okIds.push(id);
    if (!knownSet[id]) items.push(item.data);
  });
  return { ids: okIds, items: items, senders: SENDERS.length };
}

function readMessage(id) {
  const m = g(GM + '/' + encodeURIComponent(id) + '?format=full');
  const H = n => ((m.payload.headers || []).filter(h => h.name.toLowerCase() === n)[0] || {}).value || '';
  const from = H('from');
  const email = senderOf(from);
  if (SENDERS.indexOf(email) < 0) return { ok: false };
  let plain = '', html = '';
  const atts = [];
  (function walk(p) {
    if (!p) return;
    (p.parts || []).forEach(walk);
    if (p.filename && p.body && p.body.attachmentId) {
      if (/pdf/i.test(p.mimeType) || /\.pdf$/i.test(p.filename)) atts.push({ name: p.filename, mime: p.mimeType, size: p.body.size, att: p.body.attachmentId });
      else atts.push({ name: p.filename, mime: p.mimeType, size: p.body.size });
    } else if (p.body && p.body.data && p.mimeType === 'text/plain') plain += decode(p.body.data);
    else if (p.body && p.body.data && p.mimeType === 'text/html') html += decode(p.body.data);
  })(m.payload);
  const body = (html ? htmlToText(html) : plain) || m.snippet || '';
  return { ok: true, data: {
    id: m.id, date: +m.internalDate, from: from, email: email, subject: H('subject'),
    body: body.slice(0, 8000), atts: atts
  }};
}

function getAttachment(id, attId) {
  const item = readMessage(id);                       // re-checks the sender every time
  if (!item.ok) throw new Error('Not allowed');
  if (!item.data.atts.some(a => a.att === attId)) throw new Error('Not allowed');
  const a = g(GM + '/' + encodeURIComponent(id) + '/attachments/' + encodeURIComponent(attId));
  if (a.size > 8 * 1024 * 1024) throw new Error('Attachment too large');
  return { b64: a.data };
}

function decode(data) {
  return Utilities.newBlob(Utilities.base64DecodeWebSafe(data)).getDataAsString('UTF-8');
}
function htmlToText(h) {
  return h.replace(/<(style|script|head)[\s\S]*?<\/\1>/gi, '')
    .replace(/<br\s*\/?>/gi, '\n').replace(/<\/(td|th)>/gi, ' | ')
    .replace(/<\/(p|div|tr|li|h\d|table|ul|ol|section|blockquote)>/gi, '\n')
    .replace(/<[^>]+>/g, '')
    .replace(/&nbsp;/g, ' ').replace(/&amp;/g, '&').replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&quot;/g, '"').replace(/&#39;/g, "'").replace(/&#8377;/g, '₹')
    .split('\n').map(l => l.replace(/\s*\|\s*$/, '').replace(/^\s*\|\s*/, '').replace(/\s+/g, ' ').trim()).filter(Boolean).join('\n');
}

/** Run ONCE from the editor (select "authorize", press Run) to grant read-only Drive + Gmail access. */
function authorize() {
  const f = getFile('food', '');
  Logger.log('Menu OK: ' + f.name + ' (' + f.b64.length + ' chars)');
  const m = getMail([]);
  Logger.log('Placement mails found: ' + m.ids.length);
}

function sheetColors(id) {
  const url = 'https://sheets.googleapis.com/v4/spreadsheets/' + id + '?includeGridData=true&fields=' + encodeURIComponent('sheets(properties(title),data(startRow,startColumn,rowData(values(effectiveFormat(backgroundColor)))))');
  const j = g(url), out = {};
  (j.sheets || []).forEach(sh => {
    const d = sh.data && sh.data[0]; if (!d) return;
    const sr = d.startRow || 0, sc = d.startColumn || 0, arr = [];
    (d.rowData || []).forEach((row, ri) => (row.values || []).forEach((v, ci) => {
      const c = v.effectiveFormat && v.effectiveFormat.backgroundColor; if (!c) return;
      const hx = '#' + [c.red || 0, c.green || 0, c.blue || 0].map(x => Math.round(x * 255).toString(16).padStart(2, '0')).join('');
      if (hx !== '#ffffff') arr.push([sr + ri, sc + ci, hx]);
    }));
    out[sh.properties.title] = arr;
  });
  return out;
}
