const { app, BrowserWindow } = require('electron');
const path = require('path');
const http = require('http');
const os = require('os');
const fs = require('fs');

const LAN_PORT = 8080;
let cmdSeq = 0;
let cfgSeq = 0;
let commands = [];
let latestCfg = {};
let latestStatus = {};

function getLocalIp() {
  const nets = os.networkInterfaces();
  for (const name of Object.keys(nets)) {
    for (const net of nets[name] || []) {
      if (net.family === 'IPv4' && !net.internal) return net.address;
    }
  }
  return '127.0.0.1';
}

function startLanServer() {
  const server = http.createServer((req, res) => {
    res.setHeader('Access-Control-Allow-Origin', '*');
    res.setHeader('Access-Control-Allow-Methods', 'GET, POST, OPTIONS');
    res.setHeader('Access-Control-Allow-Headers', '*');
    res.setHeader('Access-Control-Allow-Private-Network', 'true');
    res.setHeader('Cache-Control', 'no-store');
    if (req.method === 'OPTIONS') { res.writeHead(200); res.end('{"ok":true}'); return; }

    const urlObj = new URL(req.url, `http://127.0.0.1:${LAN_PORT}`);
    const pathname = urlObj.pathname;

    if (pathname === '/api/poll') {
      const since = parseInt(urlObj.searchParams.get('since') || '0', 10) || 0;
      const pending = commands.filter(c => c.seq > since);
      res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8' });
      res.end(JSON.stringify({ ok: true, ip: getLocalIp(), port: LAN_PORT, seq: cmdSeq, cfgSeq, cfg: latestCfg, status: latestStatus, commands: pending }));
      return;
    }

    let chunks = [];
    req.on('data', c => chunks.push(c));
    req.on('end', () => {
      const buf = Buffer.concat(chunks);
      const bodyStr = buf.toString('utf8');
      res.setHeader('Content-Type', 'application/json; charset=utf-8');
      try {
        if (pathname === '/api/command' && req.method === 'POST') {
          const data = JSON.parse(bodyStr || '{}');
          cmdSeq += 1;
          commands.push({ seq: cmdSeq, cmd: data.cmd || '', payload: data.payload });
          if (commands.length > 60) commands.shift();
          res.writeHead(200); res.end(JSON.stringify({ ok: true, seq: cmdSeq }));
        } else if (pathname === '/api/config' && req.method === 'POST') {
          latestCfg = JSON.parse(bodyStr || '{}');
          cfgSeq += 1;
          res.writeHead(200); res.end(JSON.stringify({ ok: true, cfgSeq }));
        } else if (pathname === '/api/status' && req.method === 'POST') {
          latestStatus = JSON.parse(bodyStr || '{}');
          res.writeHead(200); res.end(JSON.stringify({ ok: true }));
        } else if (pathname === '/api/ota' && req.method === 'POST') {
          const otaDir = path.join(app.getPath('userData'), 'ota');
          fs.mkdirSync(otaDir, { recursive: true });
          const outName = `update_${Date.now()}.bin`;
          fs.writeFileSync(path.join(otaDir, outName), buf);
          res.writeHead(200); res.end(JSON.stringify({ ok: true, saved: outName, bytes: buf.length }));
        } else {
          res.writeHead(404); res.end(JSON.stringify({ ok: false, error: 'not_found' }));
        }
      } catch (err) {
        res.writeHead(400); res.end(JSON.stringify({ ok: false, error: err.message }));
      }
    });
  });

  server.on('error', err => console.warn('[LAN Server]', err.message));
  server.listen(LAN_PORT, '0.0.0.0', () => {
    console.log(`[LAN Server] Listening on http://${getLocalIp()}:${LAN_PORT}`);
  });
}

function createWindow() {
  const win = new BrowserWindow({
    width: 1280,
    height: 720,
    title: 'جامع الدر المحمدي — نظام العرض الذكي',
    backgroundColor: '#071612',
    autoHideMenuBar: true,
    webPreferences: {
      contextIsolation: true,
      nodeIntegration: false
    }
  });

  win.loadFile(path.join(__dirname, '..', 'dist-desktop', 'index.html'));
  win.maximize();
}

app.whenReady().then(() => {
  startLanServer();
  createWindow();
  app.on('activate', () => {
    if (BrowserWindow.getAllWindows().length === 0) createWindow();
  });
});

app.on('window-all-closed', () => {
  if (process.platform !== 'darwin') app.quit();
});
