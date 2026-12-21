// Merge the following pattern into the existing Electron main process.
// If your project already creates a BrowserWindow, keep its existing setup and
// add only the LAN server start/stop calls plus the role=both query parameter.
const { app, BrowserWindow } = require('electron');
const path = require('node:path');
const { startLanServer } = require('./electron-lan-server.cjs');

let lanServer = null;
let mainWindow = null;

async function createWindow() {
  mainWindow = new BrowserWindow({
    width: 1440,
    height: 900,
    minWidth: 1024,
    minHeight: 640,
    show: true,
    autoHideMenuBar: true,
    webPreferences: {
      nodeIntegration: false,
      contextIsolation: true,
      sandbox: true
    }
  });

  await mainWindow.loadFile(path.join(__dirname, '..', 'www', 'index.html'), {
    query: { role: 'both' }
  });

  mainWindow.on('closed', () => { mainWindow = null; });
}

app.whenReady().then(async () => {
  lanServer = startLanServer({
    host: '0.0.0.0',
    port: 8080,
    userDataDir: path.join(app.getPath('userData'), 'lan-server')
  });
  await createWindow();
  app.on('activate', () => { if (BrowserWindow.getAllWindows().length === 0) createWindow(); });
});

app.on('before-quit', async () => {
  if (lanServer) {
    await lanServer.close();
    lanServer = null;
  }
});

app.on('window-all-closed', () => {
  if (process.platform !== 'darwin') app.quit();
});
