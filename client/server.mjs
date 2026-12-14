import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const PUBLIC_DIR = path.join(__dirname, 'public');
const DATA_DIR = path.join(__dirname, '.data');
const TOKENS_FILE = path.join(DATA_DIR, 'tokens.json');
const PENDING_FILE = path.join(DATA_DIR, 'pending.json');
const ARCHIVE_FILE = path.join(DATA_DIR, 'journal-archive.json');

const PORT = Number(process.env.PORT || 8787);
const HOST = process.env.HOST || '127.0.0.1';

const AUTH_BASE = 'https://login.ekool.eu';
const CLIENT_ID = 'qgXNWQ0Zd7y16kDp5J8zavwjEJMY5OV2';
const REDIRECT_URI = 'ekool://auth';
const SCOPE = 'mkool-api';
const APP_VERSION = '7.6.8';

const BASES = {
  legacy: 'https://api-v2.ekool.eu/legacy',
  api: 'https://api-v2.ekool.eu',
  reactions: 'https://api.ekool.eu/v1',
  analytics: 'https://analytics.ekool.eu',
  main: 'https://postikana.ekool.eu/rest/json',
};

fs.mkdirSync(DATA_DIR, { recursive: true, mode: 0o700 });

function readJSON(file, fallback) {
  try {
    return JSON.parse(fs.readFileSync(file, 'utf8'));
  } catch {
    return fallback;
  }
}

function writeJSON(file, value, mode = 0o600) {
  const tmp = `${file}.tmp`;
  fs.writeFileSync(tmp, JSON.stringify(value, null, 2), { mode });
  fs.chmodSync(tmp, mode);
  fs.renameSync(tmp, file);
}

function b64url(buf) {
  return Buffer.from(buf).toString('base64url');
}

function md5(value) {
  return crypto.createHash('md5').update(value).digest('hex');
}

function loadTokens() {
  return readJSON(TOKENS_FILE, null);
}

function saveTokens(tokens) {
  writeJSON(TOKENS_FILE, tokens);
}

function clearTokens() {
  try {
    fs.unlinkSync(TOKENS_FILE);
  } catch {}
}

let refreshFlight = null;

async function refreshAccessToken() {
  if (refreshFlight) return refreshFlight;
  refreshFlight = (async () => {
    const tokens = loadTokens();
    if (!tokens?.refresh_token) {
      throw new Error('Нет refresh_token');
    }
    const form = new URLSearchParams();
    form.append('grant_type', 'refresh_token');
    form.append('client_id', CLIENT_ID);
    form.append('refresh_token', tokens.refresh_token);

    let lastError = null;
    for (let attempt = 1; attempt <= 3; attempt += 1) {
      try {
        const response = await fetch(`${AUTH_BASE}/oauth/token`, {
          method: 'POST',
          headers: {
            Accept: 'application/json',
            'Content-Type': 'application/x-www-form-urlencoded',
          },
          body: form.toString(),
          signal: AbortSignal.timeout(30000),
        });
        const text = await response.text();
        let data;
        try {
          data = JSON.parse(text);
        } catch {
          data = { raw: text };
        }
        if (!response.ok) {
          if (response.status === 400 || response.status === 401) {
            const error = new Error('Refresh token отклонён');
            error.status = response.status;
            error.data = data;
            throw error;
          }
          lastError = new Error(`HTTP ${response.status}`);
          continue;
        }
        const next = {
          ...tokens,
          ...data,
          refresh_token: data.refresh_token || tokens.refresh_token,
          expires_at: data.expires_in ? Date.now() + Number(data.expires_in) * 1000 : null,
          updated_at: Date.now(),
        };
        saveTokens(next);
        return next;
      } catch (error) {
        if (error.status === 400 || error.status === 401) throw error;
        lastError = error;
      }
    }
    throw lastError || new Error('Не удалось обновить токен');
  })();
  try {
    return await refreshFlight;
  } finally {
    refreshFlight = null;
  }
}

async function getValidAccessToken() {
  const tokens = loadTokens();
  if (!tokens?.access_token) {
    const error = new Error('Требуется вход');
    error.status = 401;
    throw error;
  }
  const expiring = tokens.expires_at && tokens.expires_at - 60000 < Date.now();
  if (expiring && tokens.refresh_token) {
    try {
      const refreshed = await refreshAccessToken();
      return refreshed.access_token;
    } catch {}
  }
  return tokens.access_token;
}

async function apiFetch(baseKey, endpoint, method = 'GET', payload = undefined, retried = false) {
  const base = BASES[baseKey];
  if (!base) throw new Error(`Неизвестный base: ${baseKey}`);
  if (typeof endpoint !== 'string' || !endpoint.startsWith('/')) {
    throw new Error('endpoint должен начинаться с /');
  }
  const upperMethod = String(method || 'GET').toUpperCase();
  const token = await getValidAccessToken();
  const headers = {
    Accept: 'application/json',
    Authorization: `Bearer ${token}`,
  };
  const init = { method: upperMethod, headers, signal: AbortSignal.timeout(40000) };
  if (payload !== undefined && payload !== null && upperMethod !== 'GET' && upperMethod !== 'HEAD') {
    headers['Content-Type'] = 'application/json';
    init.body = typeof payload === 'string' ? payload : JSON.stringify(payload);
  }
  const response = await fetch(`${base}${endpoint}`, init);
  const text = await response.text();
  let data;
  try {
    data = text ? JSON.parse(text) : null;
  } catch {
    data = { raw: text };
  }
  if (response.status === 401 && !retried) {
    const tokens = loadTokens();
    if (tokens?.refresh_token) {
      try {
        await refreshAccessToken();
        return await apiFetch(baseKey, endpoint, upperMethod, payload, true);
      } catch (error) {
        const wrapped = { ok: false, status: 401, data: error.data || { error: error.message } };
        return wrapped;
      }
    }
  }
  return { ok: response.ok, status: response.status, data };
}

function parseLooseHTML(html) {
  const root = { tag: '#root', attrs: {}, children: [] };
  const stack = [root];
  const voidTags = new Set(['br', 'meta', 'link', 'img', 'input', 'hr', 'col', 'area', 'base', 'embed', 'param', 'source', 'track', 'wbr']);
  const tagRe = /<!--[\s\S]*?-->|<\/?([a-zA-Z0-9:-]+)((?:"[^"]*"|'[^']*'|[^'">])*)>/g;
  let last = 0;
  let match;
  const addText = (text) => {
    if (text) stack[stack.length - 1].children.push({ tag: '#text', text });
  };
  while ((match = tagRe.exec(html))) {
    if (match.index > last) addText(html.slice(last, match.index));
    last = tagRe.lastIndex;
    if (match[0].startsWith('<!--')) continue;
    const closing = match[0].startsWith('</');
    const tag = match[1].toLowerCase();
    if (closing) {
      for (let i = stack.length - 1; i > 0; i -= 1) {
        if (stack[i].tag === tag) {
          stack.length = i;
          break;
        }
      }
      continue;
    }
    const attrs = {};
    const attrRe = /([^\s=]+)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'>]+)))?/g;
    let attrMatch;
    while ((attrMatch = attrRe.exec(match[2] || ''))) {
      attrs[attrMatch[1].toLowerCase()] = attrMatch[2] ?? attrMatch[3] ?? attrMatch[4] ?? '';
    }
    const node = { tag, attrs, children: [] };
    stack[stack.length - 1].children.push(node);
    if (!voidTags.has(tag) && !match[0].endsWith('/>')) stack.push(node);
  }
  addText(html.slice(last));
  return root;
}

function htmlText(node) {
  if (node.tag === '#text') return node.text;
  return (node.children || []).map(htmlText).join('');
}

function findNode(node, predicate) {
  if (!node) return null;
  if (node.tag && node.tag !== '#root' && predicate(node)) return node;
  for (const child of node.children || []) {
    const found = findNode(child, predicate);
    if (found) return found;
  }
  return null;
}

function collectFontTokens(node, out = []) {
  if (!node) return out;
  if (node.tag === 'font') {
    const text = decodeEntities(htmlText(node)).replace(/\u00a0/g, ' ').replace(/\s+/g, ' ').trim();
    if (text) {
      out.push({
        text,
        color: node.attrs.color || null,
        bold: Boolean(findNode(node, (child) => child.tag === 'b' || child.tag === 'strong')),
      });
    }
    return out;
  }
  for (const child of node.children || []) collectFontTokens(child, out);
  return out;
}

function decodeEntities(value) {
  return String(value)
    .replace(/&nbsp;/gi, ' ')
    .replace(/&amp;/gi, '&')
    .replace(/&lt;/gi, '<')
    .replace(/&gt;/gi, '>')
    .replace(/&quot;/gi, '"')
    .replace(/&#39;/gi, "'")
    .replace(/&#x([0-9a-f]+);/gi, (_, hex) => String.fromCodePoint(parseInt(hex, 16)))
    .replace(/&#(\d+);/g, (_, code) => String.fromCodePoint(Number(code)));
}

function cellEntries(tokens) {
  const entries = [];
  let current = null;
  let lastEntry = null;
  for (const token of tokens) {
    const text = token.text;
    const isRoom = /^[0-9]{2,4}$/.test(text) || /^[A-Za-z]?\d{2,4}[A-Za-z]?$/.test(text);
    if (token.bold) {
      current = { subject: text, teacher: '', room: '' };
      entries.push(current);
      lastEntry = current;
      continue;
    }
    if (!current) {
      current = { subject: '', teacher: '', room: '' };
      entries.push(current);
    }
    if (isRoom) {
      if (!current.room) current.room = text;
      else if (lastEntry && !lastEntry.room && lastEntry !== current) lastEntry.room = text;
      else current.room = text;
      lastEntry = current;
    } else if (!current.teacher) {
      current.teacher = text;
    } else if (!current.room) {
      current.room = text;
    } else {
      current = { subject: '', teacher: text, room: '' };
      entries.push(current);
    }
  }
  return entries.filter((entry) => entry.subject || entry.teacher || entry.room);
}

function parseUntisClassPage(html) {
  const root = parseLooseHTML(html);
  const outer = findNode(root, (node) => node.tag === 'table' && node.attrs.border === '3');
  if (!outer) throw new Error('На странице класса не найдена таблица расписания');
  const rows = outer.children.filter((node) => node.tag === 'tr');
  const grid = [];
  const place = (r, c, entry) => {
    if (!grid[r]) grid[r] = [];
    grid[r][c] = entry;
  };
  for (let r = 0; r < rows.length; r += 1) {
    let col = 0;
    const cells = rows[r].children.filter((node) => node.tag === 'td' || node.tag === 'th');
    for (const cell of cells) {
      while (grid[r] && grid[r][col]) col += 1;
      const colspan = Number(cell.attrs.colspan || 1);
      const rowspan = Number(cell.attrs.rowspan || 1);
      const entry = { cell, r, col, colspan, rowspan };
      for (let rr = r; rr < r + rowspan; rr += 1) {
        for (let cc = col; cc < col + colspan; cc += 1) place(rr, cc, entry);
      }
      col += colspan;
    }
  }
  const headerCells = (rows[0]?.children || []).filter((node) => node.tag === 'td' || node.tag === 'th').slice(1);
  const dayStarts = [];
  let colCursor = 1;
  for (const cell of headerCells) {
    const tokens = collectFontTokens(cell).map((token) => token.text);
    const name = tokens.join(' ').trim() || htmlText(cell).replace(/\s+/g, ' ').trim();
    dayStarts.push({ col: colCursor, name });
    colCursor += Number(cell.attrs.colspan || 1);
  }
  const days = dayStarts.map((day) => day.name);
  const lessons = [];
  const seenCells = new Set();
  const cells = [];
  for (let r = 1; r < rows.length; r += 1) {
    for (let col = 0; col < (grid[r]?.length || 0); col += 1) {
      const entry = grid[r][col];
      if (!entry || seenCells.has(entry.cell)) continue;
      seenCells.add(entry.cell);
      if (entry.col === 0) {
        if (entry.r === r) {
          const tokens = collectFontTokens(entry.cell).map((token) => token.text);
          const lessonIndex = Math.floor((entry.r - 1) / 2);
          lessons[lessonIndex] = { number: tokens[0] || String(lessonIndex + 1), time: tokens[1] || '' };
        }
        continue;
      }
      if (entry.r !== r) continue;
      const dayIndex = dayStarts.findIndex((day) => day.col === entry.col);
      if (dayIndex < 0) continue;
      const tokens = collectFontTokens(entry.cell);
      const lessonIndex = Math.floor((entry.r - 1) / 2);
      const span = Math.max(1, Math.round(entry.rowspan / 2));
      cells.push({
        day: dayIndex,
        lesson: lessonIndex,
        span,
        bg: entry.cell.attrs.bgcolor || null,
        color: tokens.find((token) => token.color)?.color || null,
        entries: cellEntries(tokens),
      });
    }
  }
  const className = collectFontTokens(findNode(root, (node) => node.tag === 'font' && node.attrs.size === '6')).map((t) => t.text).join(' ').trim();
  const curator = collectFontTokens(findNode(root, (node) => node.tag === 'font' && node.attrs.size === '4')).map((t) => t.text).join(' ').trim();
  const allText = decodeEntities(String(html).replace(/<[^>]+>/g, ' ')).replace(/\u00a0/g, ' ').replace(/\s+/g, ' ');
  const updatedAt = allText.match(/\b\d{2}\.\d{2}\.\d{4}\s+\d{2}:\d{2}\b/)?.[0] || null;
  return {
    className: className || null,
    curator: curator || null,
    updatedAt,
    days,
    lessons: lessons.map((lesson, index) => lesson || { number: String(index + 1), time: '' }),
    cells,
  };
}

async function fetchText(url) {
  const response = await fetch(url, {
    headers: { Accept: 'text/html,*/*', 'User-Agent': 'Mozilla/5.0 mkool-lite' },
    signal: AbortSignal.timeout(25000),
  });
  if (!response.ok) throw new Error(`HTTP ${response.status} для ${url}`);
  return response.text();
}

async function handleExternalTimetable(url, klass) {
  const pageUrl = new URL(String(url || ''));
  if (pageUrl.protocol !== 'https:' && pageUrl.protocol !== 'http:') {
    throw new Error('Допустимы только http/https URL');
  }
  if (!pageUrl.hostname.endsWith('.ee')) {
    throw new Error('Неподдерживаемый домен расписания');
  }
  const pageHtml = await fetchText(pageUrl.toString());
  const iframes = [...pageHtml.matchAll(/<iframe[^>]+src=["']([^"']+)["']/gi)].map((match) => new URL(decodeEntities(match[1]), pageUrl).toString());
  if (!iframes.length) {
    throw new Error('На странице расписания не найдены встроенные документы Untis');
  }
  let classLinks = [];
  for (const iframeUrl of iframes) {
    const iframeHtml = await fetchText(iframeUrl);
    const links = [...iframeHtml.matchAll(/<a[^>]+href=["']([^"']+)["'][^>]*>([\s\S]*?)<\/a>/gi)]
      .map((match) => ({ href: new URL(decodeEntities(match[1]), iframeUrl).toString(), label: decodeEntities(match[2].replace(/<[^>]+>/g, '')).replace(/\s+/g, ' ').trim() }))
      .filter((link) => link.label && /^[0-9]{1,2}[A-ZÕÄÖÜ]{1,3}$/i.test(link.label));
    if (links.length) {
      classLinks = links;
      break;
    }
  }
  if (!classLinks.length) throw new Error('В документах Untis не найден список классов');
  const classes = classLinks.map((link) => link.label);
  const wanted = String(klass || '').trim().toLowerCase();
  const chosen = classLinks.find((link) => link.label.toLowerCase() === wanted);
  if (!chosen) {
    return { ok: false, error: `Класс ${klass || '—'} не найден`, classes };
  }
  const classHtml = await fetchText(chosen.href);
  const parsed = parseUntisClassPage(classHtml);
  return { ok: true, source: chosen.href, classes, ...parsed };
}

function parseAuthorizeInput(input) {
  const value = String(input || '').trim();
  if (!value) throw new Error('Пустая строка');
  let code = '';
  let state = '';
  if (value.includes('code=') || value.startsWith('ekool://') || value.startsWith('http')) {
    let query = '';
    if (value.startsWith('code=')) {
      query = value;
    } else {
      const qIndex = value.indexOf('?');
      if (qIndex >= 0) query = value.slice(qIndex + 1);
    }
    const hashIndex = query.indexOf('#');
    if (hashIndex >= 0) query = query.slice(0, hashIndex);
    const params = new URLSearchParams(query);
    code = params.get('code') || '';
    state = params.get('state') || '';
  } else {
    code = value;
  }
  if (!code) throw new Error('Не найден параметр code');
  return { code, state };
}

async function handleAuthStart() {
  const verifier = b64url(crypto.randomBytes(48));
  const challenge = b64url(crypto.createHash('sha256').update(verifier).digest());
  const state = b64url(crypto.randomBytes(12));
  const pending = readJSON(PENDING_FILE, {});
  pending[state] = { verifier, created_at: Date.now() };
  const entries = Object.entries(pending).filter(([, v]) => Date.now() - v.created_at < 30 * 60 * 1000);
  writeJSON(PENDING_FILE, Object.fromEntries(entries));

  const params = new URLSearchParams({
    client_id: CLIENT_ID,
    redirect_uri: REDIRECT_URI,
    code_challenge: challenge,
    response_type: 'code',
    scope: SCOPE,
    code_challenge_method: 'S256',
    state,
  });
  const url = `${AUTH_BASE}/oauth/authorize?${params.toString()}#/ru/mobile`;
  return { url, state };
}

async function handleAuthComplete(body) {
  const { code, state } = parseAuthorizeInput(body.callback || body.code);
  const pending = readJSON(PENDING_FILE, {});
  let entry = state ? pending[state] : null;
  if (!entry) {
    const newest = Object.entries(pending).sort((a, b) => b[1].created_at - a[1].created_at)[0];
    if (!newest) throw new Error('Сессия входа не найдена, начните вход заново');
    if (state && newest[0] !== state) throw new Error('state не совпадает');
    entry = newest[1];
  }
  const form = new URLSearchParams();
  form.append('grant_type', 'authorization_code');
  form.append('client_id', CLIENT_ID);
  form.append('code', code);
  form.append('redirect_uri', REDIRECT_URI);
  form.append('code_verifier', entry.verifier);

  const response = await fetch(`${AUTH_BASE}/oauth/token`, {
    method: 'POST',
    headers: {
      Accept: 'application/json',
      'Content-Type': 'application/x-www-form-urlencoded',
    },
    body: form.toString(),
    signal: AbortSignal.timeout(30000),
  });
  const text = await response.text();
  let data;
  try {
    data = JSON.parse(text);
  } catch {
    data = { raw: text };
  }
  if (!response.ok || !data.access_token) {
    const error = new Error('Обмен кода не удался');
    error.data = { status: response.status, response: data };
    throw error;
  }
  const tokens = {
    ...data,
    expires_at: data.expires_in ? Date.now() + Number(data.expires_in) * 1000 : null,
    obtained_at: Date.now(),
  };
  saveTokens(tokens);
  for (const key of Object.keys(pending)) {
    if (key === state) delete pending[key];
  }
  writeJSON(PENDING_FILE, pending);
  return { ok: true, expires_at: tokens.expires_at };
}

function buildCommon(body) {
  const version = body.version || APP_VERSION;
  const reversed = version.split('').reverse().join('');
  const userAgent = body.userAgent || 'Android';
  const langCode = body.langCode || '';
  const deviceId = body.deviceId || '';
  const pushType = body.pushType || '';
  const localTime = body.localTime || Date.now();
  const payload = {
    version,
    ...(body.personId !== undefined && body.personId !== null ? { personId: body.personId } : {}),
    userAgent,
    localTime,
    appType: 'MKOOL',
  };
  const source = `${langCode}${reversed}${deviceId}${userAgent}${pushType}${version}${localTime}`;
  payload.checksum = md5(source);
  return payload;
}

function readBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let size = 0;
    req.on('data', (chunk) => {
      size += chunk.length;
      if (size > 5 * 1024 * 1024) {
        reject(new Error('Слишком большое тело запроса'));
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });
    req.on('end', () => {
      const raw = Buffer.concat(chunks).toString('utf8');
      if (!raw) return resolve({});
      try {
        resolve(JSON.parse(raw));
      } catch {
        reject(new Error('Некорректный JSON'));
      }
    });
    req.on('error', reject);
  });
}

function sendJSON(res, status, value) {
  const body = JSON.stringify(value);
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Cache-Control': 'no-store',
  });
  res.end(body);
}

const MIME = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.ico': 'image/x-icon',
};

function serveStatic(res, pathname) {
  const rel = pathname === '/' ? '/index.html' : pathname;
  const target = path.resolve(PUBLIC_DIR, `.${rel}`);
  if (!target.startsWith(PUBLIC_DIR)) {
    res.writeHead(403);
    res.end('Forbidden');
    return;
  }
  let file = target;
  try {
    if (fs.statSync(file).isDirectory()) file = path.join(file, 'index.html');
    const data = fs.readFileSync(file);
    res.writeHead(200, {
      'Content-Type': MIME[path.extname(file)] || 'application/octet-stream',
      'Cache-Control': 'no-cache',
    });
    res.end(data);
  } catch {
    res.writeHead(404);
    res.end('Not found');
  }
}

async function route(req, res) {
  const url = new URL(req.url, `http://${req.headers.host || 'localhost'}`);
  const pathname = url.pathname;

  if (req.method === 'GET' && pathname === '/api/status') {
    const tokens = loadTokens();
    if (!tokens?.access_token) {
      return sendJSON(res, 200, { authorized: false });
    }
    if (tokens.expires_at && tokens.expires_at - 60000 < Date.now() && tokens.refresh_token) {
      try {
        await refreshAccessToken();
      } catch (error) {
        return sendJSON(res, 200, {
          authorized: false,
          expired: true,
          error: error.data || error.message,
        });
      }
    }
    const fresh = loadTokens();
    return sendJSON(res, 200, {
      authorized: Boolean(fresh?.access_token),
      expires_at: fresh?.expires_at || null,
      has_refresh: Boolean(fresh?.refresh_token),
    });
  }

  if (req.method === 'POST' && pathname === '/api/auth/start') {
    return sendJSON(res, 200, await handleAuthStart());
  }

  if (req.method === 'POST' && pathname === '/api/auth/complete') {
    const body = await readBody(req);
    return sendJSON(res, 200, await handleAuthComplete(body));
  }

  if (req.method === 'POST' && pathname === '/api/auth/logout') {
    clearTokens();
    try {
      await apiFetch('legacy', '/logout', 'POST', {});
    } catch {}
    return sendJSON(res, 200, { ok: true });
  }

  if (req.method === 'POST' && pathname === '/api/common') {
    const body = await readBody(req);
    return sendJSON(res, 200, buildCommon(body));
  }

  if (req.method === 'GET' && pathname === '/api/external-timetable') {
    const ttUrl = url.searchParams.get('url') || '';
    const klass = url.searchParams.get('klass') || '';
    if (!ttUrl) return sendJSON(res, 400, { ok: false, error: 'url обязателен' });
    try {
      return sendJSON(res, 200, await handleExternalTimetable(ttUrl, klass));
    } catch (error) {
      return sendJSON(res, 200, { ok: false, error: error.message || String(error) });
    }
  }

  if (req.method === 'GET' && pathname === '/api/journal/archive') {
    const studentId = String(url.searchParams.get('studentId') || '');
    if (!studentId) return sendJSON(res, 400, { ok: false, error: 'studentId обязателен' });
    const archive = readJSON(ARCHIVE_FILE, {});
    return sendJSON(res, 200, { ok: true, grades: Array.isArray(archive[studentId]) ? archive[studentId] : [] });
  }

  if (req.method === 'POST' && pathname === '/api/journal/archive') {
    const body = await readBody(req);
    const studentId = String(body.studentId || '');
    if (!studentId) return sendJSON(res, 400, { ok: false, error: 'studentId обязателен' });
    const incoming = Array.isArray(body.grades) ? body.grades : [];
    const archive = readJSON(ARCHIVE_FILE, {});
    const map = new Map();
    for (const grade of Array.isArray(archive[studentId]) ? archive[studentId] : []) {
      if (grade && grade.id !== undefined && grade.id !== null) map.set(String(grade.id), grade);
    }
    for (const grade of incoming) {
      if (grade && grade.id !== undefined && grade.id !== null) map.set(String(grade.id), grade);
    }
    const merged = [...map.values()];
    archive[studentId] = merged;
    writeJSON(ARCHIVE_FILE, archive);
    return sendJSON(res, 200, { ok: true, count: merged.length, grades: merged });
  }

  if (req.method === 'GET' && pathname === '/api/calc/subjects') {
    const archive = readJSON(ARCHIVE_FILE, {});
    const requested = url.searchParams.get('studentId');
    const studentId = requested && archive[requested] ? requested : Object.keys(archive)[0];
    const grades = studentId && Array.isArray(archive[studentId]) ? archive[studentId] : [];
    const grouped = new Map();
    for (const grade of grades) {
      const value = String(grade?.abbr ?? '').trim();
      if (!/^[1-5]$/.test(value)) continue;
      const subject = String(grade?.subjectName || 'Без предмета');
      if (!grouped.has(subject)) grouped.set(subject, []);
      grouped.get(subject).push(Number(value));
    }
    const subjects = [...grouped.entries()]
      .map(([name, values]) => ({ name, grades: values }))
      .sort((a, b) => a.name.localeCompare(b.name, 'ru'));
    return sendJSON(res, 200, { ok: true, studentId: studentId || null, subjects });
  }

  if (req.method === 'POST' && pathname === '/api/proxy') {
    const body = await readBody(req);
    try {
      const result = await apiFetch(
        body.base || 'legacy',
        body.endpoint,
        body.method || 'GET',
        body.payload,
      );
      return sendJSON(res, 200, result);
    } catch (error) {
      return sendJSON(res, 200, {
        ok: false,
        status: error.status || 0,
        error: error.message,
        data: error.data || null,
      });
    }
  }

  if (pathname.startsWith('/api/')) {
    return sendJSON(res, 404, { error: 'Неизвестный маршрут' });
  }

  if (req.method === 'GET' || req.method === 'HEAD') {
    return serveStatic(res, pathname);
  }

  res.writeHead(405);
  res.end('Method not allowed');
}

const server = http.createServer((req, res) => {
  route(req, res).catch((error) => {
    sendJSON(res, 500, { error: error.message || String(error), data: error.data || null });
  });
});

server.listen(PORT, HOST, () => {
  console.log(`mKool Lite: http://${HOST}:${PORT}`);
});
