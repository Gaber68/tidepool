// Shares a music folder with the Tidepool phone app. Usage: node server.js [music folder]
const http = require('node:http');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const crypto = require('node:crypto');
const { execFile, spawn } = require('node:child_process');
const { promisify } = require('node:util');
const { pipeline } = require('node:stream/promises');
const { openStore, readBody, readJson } = require('./store.js');

const PORT = 8787;
const PANEL_PORT = 8788;
const AUDIO = /\.(mp3|m4a|aac|flac|ogg|opus|wav)$/i;
const TYPES = {
  mp3: 'audio/mpeg', m4a: 'audio/mp4', aac: 'audio/aac', flac: 'audio/flac', ogg: 'audio/ogg', opus: 'audio/ogg', wav: 'audio/wav',
};

async function findSongs(dir) {
  const entries = await fs.promises.readdir(dir, { recursive: true, withFileTypes: true });
  const files = entries.filter((e) => e.isFile() && AUDIO.test(e.name));
  return Promise.all(files.map(async (e) => {
    const full = path.join(e.parentPath, e.name);
    const { size, birthtimeMs, mtimeMs } = await fs.promises.stat(full);
    return { path: path.relative(dir, full).split(path.sep).join('/'), full, size, added: birthtimeMs, changed: mtimeMs };
  }));
}

/** The full path of a song the client asked for, or null if it isn't a song inside the folder. */
function songFile(dir, asked) {
  const file = path.resolve(dir, asked ?? '');
  return file.startsWith(dir + path.sep) && AUDIO.test(file) ? file : null;
}

/** Sends a song, or the part of it that a browser asks for when you skip around in it. */
async function sendSong(req, res, file) {
  const handle = await fs.promises.open(file);
  const { size } = await handle.stat();
  const range = /^bytes=(\d+)-(\d*)$/.exec(req.headers.range ?? '');
  const start = range ? Number(range[1]) : 0;
  const end = range?.[2] ? Math.min(Number(range[2]), size - 1) : size - 1;
  if (start > end) {
    await handle.close();
    return size && range ? res.writeHead(416, { 'Content-Range': `bytes */${size}` }).end() : res.writeHead(200, { 'Content-Length': 0 }).end();
  }
  res.writeHead(range ? 206 : 200, {
    'Content-Type': TYPES[path.extname(file).slice(1).toLowerCase()],
    'Content-Length': end - start + 1,
    'Accept-Ranges': 'bytes',
    ...(range && { 'Content-Range': `bytes ${start}-${end}/${size}` }),
  });
  await pipeline(handle.createReadStream({ start, end }), res);
}

function codeMatches(given, code) {
  const hash = (s) => crypto.createHash('sha256').update(s).digest();
  return crypto.timingSafeEqual(hash(given ?? ''), hash(code));
}

function createServer(musicDir, code, store) {
  const dir = path.resolve(musicDir);
  // shortcut: plain HTTP, so only use it on Wi-Fi you trust; add TLS before using it anywhere else.
  const server = http.createServer(async (req, res) => {
    const fail = (status) => res.writeHead(status).end();
    try {
      if (!codeMatches(req.headers['x-code'], code)) return fail(401);
      const url = new URL(req.url, 'http://pc');
      const song = url.searchParams.get('path') ?? '';
      if (req.method === 'POST' && url.pathname === '/sync') {
        store.merge(await readJson(req));
        server.phoneSeen = Date.now();
        return res.writeHead(200, { 'Content-Type': 'application/json' }).end(JSON.stringify(store.shared));
      }
      if (req.method === 'POST' && url.pathname === '/cover') {
        const updated = store.setCover(song, await readBody(req, 5_000_000), Number(url.searchParams.get('updated')));
        return res.writeHead(200).end(String(updated));
      }
      if (req.method !== 'GET') return fail(405);
      if (url.pathname === '/cover') {
        const file = store.cover(song)?.file;
        return file ? res.writeHead(200, { 'Content-Type': 'image/jpeg' }).end(await fs.promises.readFile(file)) : fail(404);
      }
      if (url.pathname === '/songs') {
        const songs = (await findSongs(dir)).map((s) => `${s.size}\t${s.path}`);
        return res.writeHead(200, { 'Content-Type': 'text/plain; charset=utf-8' }).end(songs.join('\n'));
      }
      if (url.pathname !== '/file') return fail(404);
      const file = songFile(dir, song);
      if (!file) return fail(404);
      await sendSong(req, res, file);
    } catch (err) {
      if (res.headersSent) return res.destroy();
      if (!err.status && err.code !== 'ENOENT') console.error(err.message);
      req.resume();
      fail(err.status ?? (err.code === 'ENOENT' ? 404 : 500));
    }
  });
  server.phoneSeen = 0;
  return server;
}

function loadCode() {
  const file = path.join(__dirname, 'pairing-code.txt');
  if (!fs.existsSync(file)) {
    const letters = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
    fs.writeFileSync(file, Array.from({ length: 8 }, () => letters[crypto.randomInt(letters.length)]).join(''));
  }
  return fs.readFileSync(file, 'utf8').trim();
}

function addresses() {
  return Object.entries(os.networkInterfaces()).flatMap(([name, list]) =>
    list.filter((a) => a.family === 'IPv4' && !a.internal).map((a) => ({ name, address: a.address })));
}

/** Builds Tidepool's window with the compiler that comes with Windows, unless that was already done. Returns null if it can't. */
async function windowApp() {
  const folder = path.join(__dirname, 'window');
  const [source, app] = ['Tidepool.cs', 'Tidepool.exe'].map((name) => path.join(folder, name));
  try {
    const built = fs.existsSync(app) && fs.statSync(app).mtimeMs >= fs.statSync(source).mtimeMs;
    if (!built) {
      const compiler = path.join(process.env.SystemRoot, 'Microsoft.NET/Framework64/v4.0.30319/csc.exe');
      const parts = ['Core', 'WinForms'].map((name) => `/r:Microsoft.Web.WebView2.${name}.dll`);
      await promisify(execFile)(compiler, ['/nologo', '/target:winexe', '/platform:x64', '/optimize', '/win32icon:Tidepool.ico', '/r:System.Web.Extensions.dll', ...parts, '/out:Tidepool.exe', 'Tidepool.cs'], { cwd: folder });
    }
  } catch (err) {
    console.log(`Could not build Tidepool's own window. ${err.stdout ?? err.message}`);
    return fs.existsSync(app) ? app : null; // an older one is better than none
  }
  return app;
}

/** Starts a program and says whether that worked. */
const launch = (command, args) => new Promise((done) => {
  const child = spawn(command, args, { detached: true, stdio: 'ignore' });
  child.on('spawn', () => { child.unref(); done(true); }).on('error', () => done(false));
});

/** Without Tidepool's own window: opens the panel in an Edge window, or as a normal browser tab. */
async function openBrowser() {
  const url = `http://127.0.0.1:${PANEL_PORT}/`;
  const edge = [process.env['ProgramFiles(x86)'], process.env.ProgramFiles]
    .map((root) => path.join(root ?? '', 'Microsoft/Edge/Application/msedge.exe')).find((file) => fs.existsSync(file));
  if (edge && await launch(edge, [`--app=${url}`, '--window-size=1320,860'])) return;
  if (!await launch('explorer.exe', [url])) console.log(`Open ${url} in your browser.`);
}

module.exports = { AUDIO, addresses, createServer, findSongs, sendSong, songFile };

/** [own] is true when Tidepool's window runs this. Otherwise it runs in a console, with the panel in a browser. */
function serve(dir, own) {
  if (!fs.existsSync(dir)) {
    console.error(`Music folder not found: ${dir}`);
    process.exit(1);
  }
  const code = loadCode();
  const failed = (err) => {
    if (err.code !== 'EADDRINUSE') {
      console.error(err.message);
      process.exit(1);
    }
    if (own) process.exit(3); // the window shows the one that is already running
    console.log('Tidepool is already running. Opening its panel.');
    openBrowser().then(() => process.exit(0));
  };
  const { createPanel } = require('./panel.js');
  const store = openStore(path.join(__dirname, 'data'));
  const phone = createServer(dir, code, store).on('error', failed);
  createPanel(dir, code, PORT, store, phone).on('error', failed).listen(PANEL_PORT, '127.0.0.1', () => {
    phone.listen(PORT, '0.0.0.0', () => {
      if (own) return console.log('ready');
      // The address and code are only in the panel, where they can be hidden.
      console.log(`Sharing: ${dir}\nPanel: http://127.0.0.1:${PANEL_PORT}/\nKeep this window open. Close it to stop Tidepool.`);
      openBrowser();
    });
  });
  if (own) process.stdin.on('close', () => process.exit(0)).resume(); // closes together with Tidepool's window
}

if (require.main === module) {
  const own = process.argv[2] === '--serve';
  const folder = process.argv[own ? 3 : 2];
  const dir = path.resolve(folder ?? path.join(os.homedir(), 'Music'));
  if (own) serve(dir, true);
  else windowApp().then(async (app) => { if (!app || !await launch(app, folder ? [dir] : [])) serve(dir, false); });
}
