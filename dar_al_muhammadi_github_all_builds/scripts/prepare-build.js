const fs = require('fs');
const path = require('path');

const role = process.argv[2] || 'both';
const outMap = { tv: 'dist-tv', controller: 'dist-controller', both: 'dist-desktop' };
const outDir = path.join(__dirname, '..', outMap[role] || 'dist-desktop');
const srcHtml = path.join(__dirname, '..', 'www', 'index.html');

fs.mkdirSync(outDir, { recursive: true });
let html = fs.readFileSync(srcHtml, 'utf8');

const buildConfig = {
  role,
  lanPort: 8080,
  tvPackageId: 'sy.damascus.daralmuhammadi.tv',
  controllerPackageId: 'sy.damascus.daralmuhammadi.controller'
};

const injectTag = `<script>window.__DAR_BUILD_CONFIG__ = ${JSON.stringify(buildConfig)};</script>\n`;
if (html.includes('</head>')) {
  html = html.replace('</head>', injectTag + '</head>');
} else {
  html = injectTag + html;
}

fs.writeFileSync(path.join(outDir, 'index.html'), html, 'utf8');
console.log(`[prepare-build] Built ${outDir}/index.html for role="${role}"`);
