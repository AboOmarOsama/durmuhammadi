'use strict';

// LAN API server for Dar Al-Muhammadi V6.1.
// Node.js built-ins only; no npm dependency required.
const http = require('node:http');
const os = require('node:os');
const fs = require('node:fs');
const path = require('node:path');

const ALLOWED_COMMANDS = new Set([
  'home', 'slideshow', 'mushaf_rule', 'adhkar', 'lesson_open_demo',
  'lesson_scroll', 'lesson_zoom', 'lesson_blackout', 'lesson_next', 'lesson_prev',
  'lesson_close', 'lesson_open_html', 'urgent_banner', 'urgent_hide', 'static',
  'sleep', 'sim_full', 'daily_ayah', 'lesson_pdf_prev', 'lesson_pdf_next',
  'lesson_pdf_goto', 'lesson_pan', 'lesson_open_pdf_data', 'lesson_open_img_data',
  'mushaf_prev', 'mushaf_next', 'slide_prev', 'slide_next', 'pointer_move',
  'pointer_hide', 'pointer_pulse', 'toggle_pause'
]);

const MAX_JSON_BYTES = 40 * 1024 * 1024;
const MAX_UPLOAD_BYTES = 40 * 1024 * 1024;

function getLocalIPv4() {
  const interfaces = os.networkInterfaces();
  const candidates = [];
  for (const entries of Object.values(interfaces)) {
    for (const entry of (entries || [])) {
      if (entry.family === 'IPv4' && !entry.internal && !entry.address.startsWith('169.254.')) {
        candidates.push(entry.address);
      }
    }
  }
  return candidates.find(ip => ip.startsWith('192.168.'))
    || candidates.find(ip => ip.startsWith('10.'))
    || candidates.find(ip => /^172\.(1[6-9]|2\d|3[01])\./.test(ip))
    || candidates[0]
    || '127.0.0.1';
}

function isPrivateIPv4(value) {
  let ip = String(value || '').replace(/^::ffff:/i, '').replace(/^\[|\]$/g, '');
  if (ip === '::1' || ip === 'localhost') return true;
  const m = ip.match(/^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/);
  if (!m) return ip.startsWith('fc') || ip.startsWith('fd') || ip.startsWith('fe80:');
  const a = Number(m[1]), b = Number(m[2]);
  if ([a, b, Number(m[3]), Number(m[4])].some(n => n < 0 || n > 255)) return false;
  return a === 10 || a === 127 || (a === 192 && b === 168)
    || (a === 172 && b >= 16 && b <= 31) || (a === 169 && b === 254);
}

function safeFilename(input) {
  const base = path.basename(String(input || 'update.bin')).replace(/[^\p{L}\p{N}._-]/gu, '_').slice(0, 100);
  return base || 'update.bin';
}

function sendJson(res, status, value) {
  const data = Buffer.from(JSON.stringify(value));
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': data.length,
    'Cache-Control': 'no-store, no-cache, must-revalidate',
    'Access-Control-Allow-Origin': '*',
    'Access-Control-Allow-Methods': 'GET, POST, OPTIONS',
    'Access-Control-Allow-Headers': 'Content-Type, Accept',
    'Access-Control-Max-Age': '600',
    'X-Content-Type-Options': 'nosniff'
  });
  res.end(data);
}

function readBody(req, maxBytes) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let total = 0;
    req.on('data', chunk => {
      total += chunk.length;
      if (total > maxBytes) {
        reject(Object.assign(new Error('BODY_TOO_LARGE'), { statusCode: 413 }));
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });
    req.on('end', () => resolve(Buffer.concat(chunks)));
    req.on('error', reject);
  });
}

function parseMultipartFile(buffer, contentType) {
  const boundaryMatch = String(contentType || '').match(/boundary=(?:"([^"]+)"|([^;]+))/i);
  if (!boundaryMatch) throw new Error('MULTIPART_BOUNDARY_MISSING');
  const boundary = Buffer.from('--' + (boundaryMatch[1] || boundaryMatch[2]).trim());
  const first = buffer.indexOf(boundary);
  if (first < 0) throw new Error('MULTIPART_BOUNDARY_NOT_FOUND');
  const headerStart = first + boundary.length + 2;
  const headerEnd = buffer.indexOf(Buffer.from('\r\n\r\n'), headerStart);
  if (headerEnd < 0) throw new Error('MULTIPART_HEADERS_INVALID');
  const headers = buffer.subarray(headerStart, headerEnd).toString('utf8');
  const nameMatch = headers.match(/filename\*?=(?:UTF-8''|\\?")?([^;"\r\n]+)/i);
  const filename = safeFilename(nameMatch ? decodeURIComponent(nameMatch[1].replace(/\\"/g, '').trim()) : 'update.bin');
  const dataStart = headerEnd + 4;
  const dataEnd = buffer.indexOf(Buffer.concat([Buffer.from('\r\n'), boundary]), dataStart);
  if (dataEnd < 0) throw new Error('MULTIPART_DATA_TERMINATOR_MISSING');
  return { filename, bytes: buffer.subarray(dataStart, dataEnd) };
}

function startLanServer(options = {}) {
  const port = Number(options.port || 8080);
  const host = options.host || '0.0.0.0';
  if (!Number.isInteger(port) || port < 1 || port > 65535) throw new Error('Invalid LAN server port');
  const dataDir = options.userDataDir || path.join(os.homedir(), '.dar-al-muhammadi');
  const uploadDir = path.join(dataDir, 'updates');
  const stateFile = path.join(dataDir, 'lan-state.json');
  fs.mkdirSync(uploadDir, { recursive: true });

  let state = { seq: 0, cfgSeq: 0, cfg: {}, status: {}, commands: [] };
  try {
    const saved = JSON.parse(fs.readFileSync(stateFile, 'utf8'));
    state.cfgSeq = Number(saved.cfgSeq) || 0;
    state.cfg = saved.cfg && typeof saved.cfg === 'object' ? saved.cfg : {};
    state.status = saved.status && typeof saved.status === 'object' ? saved.status : {};
  } catch (_) { /* first run */ }

  function persist() {
    const tmp = stateFile + '.tmp';
    fs.writeFileSync(tmp, JSON.stringify({ cfgSeq: state.cfgSeq, cfg: state.cfg, status: state.status }, null, 2));
    fs.renameSync(tmp, stateFile);
  }

  const server = http.createServer(async (req, res) => {
    res.setHeader('Access-Control-Allow-Origin', '*');
    res.setHeader('Access-Control-Allow-Methods', 'GET, POST, OPTIONS');
    res.setHeader('Access-Control-Allow-Headers', 'Content-Type, Accept');
    res.setHeader('Cache-Control', 'no-store, no-cache, must-revalidate');
    if (req.method === 'OPTIONS') {
      res.writeHead(204, {
        'Access-Control-Allow-Origin': '*',
        'Access-Control-Allow-Methods': 'GET, POST, OPTIONS',
        'Access-Control-Allow-Headers': 'Content-Type, Accept',
        'Access-Control-Max-Age': '600',
        'Content-Length': '0'
      });
      return res.end();
    }

    const remote = req.socket.remoteAddress || '';
    if (!isPrivateIPv4(remote)) return sendJson(res, 403, { ok: false, error: 'PRIVATE_LAN_ONLY' });

    let url;
    try { url = new URL(req.url, `http://${req.headers.host || 'localhost'}`); }
    catch (_) { return sendJson(res, 400, { ok: false, error: 'BAD_URL' }); }

    const ip = getLocalIPv4();
    const common = { ok: true, apiVersion: 1, ip, port, seq: state.seq, cfgSeq: state.cfgSeq, cfg: state.cfg, status: state.status, syncedTimeMs: Date.now() };

    try {
      if (req.method === 'GET' && url.pathname === '/api/health') {
        return sendJson(res, 200, common);
      }
      if (req.method === 'GET' && url.pathname === '/api/poll') {
        const since = Math.max(0, Number(url.searchParams.get('since')) || 0);
        const commands = state.commands.filter(item => item.seq > since).slice(-200);
        return sendJson(res, 200, { ...common, commands });
      }
      if (req.method === 'GET' && url.pathname === '/api/status') {
        return sendJson(res, 200, { ok: true, status: state.status, syncedTimeMs: Date.now() });
      }
      if (req.method === 'POST' && url.pathname === '/api/command') {
        const raw = await readBody(req, MAX_JSON_BYTES);
        const body = JSON.parse(raw.toString('utf8') || '{}');
        const cmd = String(body.cmd || '');
        if (!ALLOWED_COMMANDS.has(cmd)) return sendJson(res, 400, { ok: false, error: 'COMMAND_NOT_ALLOWED' });
        const item = { seq: ++state.seq, cmd, payload: body.payload === undefined ? null : body.payload, at: Date.now() };
        state.commands.push(item);
        if (state.commands.length > 300) state.commands.splice(0, state.commands.length - 300);
        return sendJson(res, 200, { ok: true, seq: item.seq, accepted: true });
      }
      if (req.method === 'POST' && url.pathname === '/api/config') {
        const raw = await readBody(req, MAX_JSON_BYTES);
        const body = JSON.parse(raw.toString('utf8') || '{}');
        if (!body || typeof body !== 'object' || Array.isArray(body)) return sendJson(res, 400, { ok: false, error: 'CONFIG_INVALID' });
        delete body.deviceRole;
        state.cfg = body;
        state.cfgSeq++;
        persist();
        return sendJson(res, 200, { ok: true, cfgSeq: state.cfgSeq });
      }
      if (req.method === 'POST' && url.pathname === '/api/status') {
        const raw = await readBody(req, 256 * 1024);
        const body = JSON.parse(raw.toString('utf8') || '{}');
        state.status = body && typeof body === 'object' ? body : {};
        persist();
        return sendJson(res, 200, { ok: true, status: state.status, syncedTimeMs: Date.now() });
      }
      if (req.method === 'POST' && url.pathname === '/api/ota') {
        const raw = await readBody(req, MAX_UPLOAD_BYTES);
        const file = parseMultipartFile(raw, req.headers['content-type']);
        if (!file.bytes.length) return sendJson(res, 400, { ok: false, error: 'EMPTY_FILE' });
        const finalName = `${Date.now()}-${file.filename}`;
        const destination = path.join(uploadDir, finalName);
        fs.writeFileSync(destination, file.bytes);
        return sendJson(res, 200, { ok: true, filename: finalName, bytes: file.bytes.length, savedTo: destination, installRequiresUserConfirmation: true });
      }
      return sendJson(res, 404, { ok: false, error: 'NOT_FOUND' });
    } catch (error) {
      const status = error.statusCode || (error instanceof SyntaxError ? 400 : 500);
      return sendJson(res, status, { ok: false, error: error.message || 'SERVER_ERROR' });
    }
  });

  server.on('error', error => {
    if (typeof options.onError === 'function') options.onError(error);
    else process.stderr.write('[DarLAN] LAN server error: ' + (error && error.message ? error.message : String(error)) + '\n');
  });
  server.headersTimeout = 15000;
  server.requestTimeout = 180000;
  server.keepAliveTimeout = 5000;
  server.listen(port, host);

  return {
    server,
    port,
    get ip() { return getLocalIPv4(); },
    close() { return new Promise(resolve => server.close(() => resolve())); }
  };
}

module.exports = { startLanServer, getLocalIPv4 };
