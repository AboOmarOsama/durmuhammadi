'use strict';
const assert = require('node:assert/strict');
const http = require('node:http');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { startLanServer } = require('../electron/electron-lan-server.cjs');

const port = Number(process.env.DAR_TEST_PORT || 18765);
const temp = fs.mkdtempSync(path.join(os.tmpdir(), 'dar-v61-test-'));
const api = startLanServer({ host: '127.0.0.1', port, userDataDir: temp });

function request(method, route, payload, headers = {}) {
  return new Promise((resolve, reject) => {
    const req = http.request({ host: '127.0.0.1', port, method, path: route, headers }, res => {
      const chunks = [];
      res.on('data', chunk => chunks.push(chunk));
      res.on('end', () => {
        const body = Buffer.concat(chunks).toString('utf8');
        resolve({ status: res.statusCode, headers: res.headers, body: body ? JSON.parse(body) : null });
      });
    });
    req.on('error', reject);
    if (payload) req.write(payload);
    req.end();
  });
}

(async () => {
  try {
    await new Promise(resolve => setTimeout(resolve, 100));
    const health = await request('GET', '/api/health');
    assert.equal(health.status, 200); assert.equal(health.body.ok, true);

    const command = await request('POST', '/api/command', JSON.stringify({ cmd: 'home', payload: null }), { 'Content-Type': 'text/plain' });
    assert.equal(command.body.accepted, true);
    const poll = await request('GET', '/api/poll?since=0');
    assert.equal(poll.body.commands.length, 1); assert.equal(poll.body.commands[0].cmd, 'home');

    const badCommand = await request('POST', '/api/command', JSON.stringify({ cmd: 'shell', payload: null }), { 'Content-Type': 'text/plain' });
    assert.equal(badCommand.status, 400);

    const config = await request('POST', '/api/config', JSON.stringify({ theme: 'light', deviceRole: 'controller' }), { 'Content-Type': 'text/plain' });
    assert.equal(config.body.ok, true);
    const statusPost = await request('POST', '/api/status', JSON.stringify({ mode: 'dashboard' }), { 'Content-Type': 'text/plain' });
    assert.equal(statusPost.body.ok, true);
    const statusGet = await request('GET', '/api/status');
    assert.equal(statusGet.body.status.mode, 'dashboard');

    const boundary = '----DarV61Boundary';
    const content = Buffer.from('fake-apk-for-test-only');
    const multipart = Buffer.concat([
      Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="file"; filename="demo.apk"\r\nContent-Type: application/vnd.android.package-archive\r\n\r\n`),
      content,
      Buffer.from(`\r\n--${boundary}--\r\n`)
    ]);
    const ota = await request('POST', '/api/ota', multipart, {
      'Content-Type': `multipart/form-data; boundary=${boundary}`,
      'Content-Length': multipart.length
    });
    assert.equal(ota.body.ok, true); assert.equal(ota.body.bytes, content.length);
    assert.equal(fs.existsSync(ota.body.savedTo), true);

    const preflight = await request('OPTIONS', '/api/health');
    assert.equal(preflight.status, 204);
    console.log('PASS: /api/health, /api/poll, /api/command, /api/config, /api/status, /api/ota, CORS OPTIONS');
  } finally {
    await api.close();
    fs.rmSync(temp, { recursive: true, force: true });
  }
})().catch(err => { console.error(err); process.exitCode = 1; });
