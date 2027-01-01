import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';

const port = Number(process.env.PORT || 3000);
const gradlePath = path.resolve(process.cwd(), 'app/build.gradle');

function readAppVersion() {
  try {
    const content = fs.readFileSync(gradlePath, 'utf8');
    const match = content.match(/versionName\s+['"]([^'"]+)['"]/);
    return match ? `v${match[1]}` : 'Android';
  } catch {
    return 'Android';
  }
}

const server = http.createServer((_req, res) => {
  const version = readAppVersion();
  const html = `<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>Transcriber (${version}) — Native Android Workspace</title>
  <style>
    body {
      margin: 0;
      min-height: 100vh;
      display: grid;
      place-items: center;
      font-family: system-ui, -apple-system, sans-serif;
      background: #111318;
      color: #e6e8ee;
      padding: 24px;
      box-sizing: border-box;
    }
    main {
      max-width: 460px;
      background: #1a1e26;
      border: 1px solid #2b313f;
      border-radius: 14px;
      padding: 24px;
    }
    h1 { margin: 0 0 8px; font-size: 20px; }
    p { margin: 0; color: #a7b0c2; font-size: 14px; line-height: 1.5; }
    code { color: #9ecbff; }
  </style>
</head>
<body>
  <main>
    <h1>Transcriber ${version}</h1>
    <p>This repository is a native Android application (<code>app/</code>). This lightweight keep-alive server runs only so the workspace preview monitor stays quiet while you edit.</p>
  </main>
</body>
</html>`;
  res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
  res.end(html);
});

server.listen(port, '0.0.0.0', () => {
  console.log(`Transcriber keep-alive server listening on http://0.0.0.0:${port}`);
});

for (const signal of ['SIGINT', 'SIGTERM']) {
  process.on(signal, () => server.close(() => process.exit(0)));
}
