const { app, BrowserWindow } = require('electron');
const path = require('path');
function createWindow() {
  const win = new BrowserWindow({
    width: 1180, height: 820, minWidth: 820, minHeight: 600,
    title: 'تحكم شاشات جامع الدر المحمدي',
    autoHideMenuBar: true, backgroundColor: '#071610',
    webPreferences: { nodeIntegration: false, contextIsolation: true }
  });
  win.loadFile(path.join(__dirname, 'www', 'index.html'));
}
app.whenReady().then(createWindow);
app.on('window-all-closed', () => { if (process.platform !== 'darwin') app.quit(); });
