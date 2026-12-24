// The Tidepool window on this PC. It listens on 127.0.0.1 only, so other devices can't reach it.
const http = require('node:http');
const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');
const { execFile } = require('node:child_process');
const { pipeline } = require('node:stream/promises');
const { parseFile } = require('music-metadata');
const { Refused, readBody, readJson } = require('./store.js');
const { openDiscord } = require('./discord.js');
const { AUDIO, addresses, findSongs, sendSong, songFile } = require('./server.js');

const PAGES = {
  '/': ['index.html', 'text/html; charset=utf-8'],
  '/style.css': ['style.css', 'text/css; charset=utf-8'],
  '/app.js': ['app.js', 'text/javascript; charset=utf-8'],
};
const BAD_NAME = /[<>:"/\\|?*\x00-\x1f]|^\.|^\s|[. ]$|^(con|prn|aux|nul|com\d|lpt\d)(\.|$)/i;
const goodName = (name) => name.length > 0 && name.length <= 150 && !BAD_NAME.test(name);

const known = new Map();
async function tagsOf(song) {
  const stamp = `${song.size}/${song.changed}`;
  const old = known.get(song.full);
  if (old?.stamp === stamp) return old;
  let tags = { stamp, artist: '', cover: false };
  try {
    const { common } = await parseFile(song.full);
    tags = { stamp, artist: common.artist ?? '', cover: Boolean(common.picture?.length) };
  } catch {
    // A damaged file is still listed, just without an artist or cover.
  }
  known.set(song.full, tags);
  return tags;
}

async function library(dir, store) {
  const songs = await findSongs(dir);
  const waiting = [...songs.keys()];
  const result = [];
  await Promise.all(Array.from({ length: 8 }, async () => {
    for (let i = waiting.pop(); i !== undefined; i = waiting.pop()) {
      const { artist, cover } = await tagsOf(songs[i]);
      const chosen = store.cover(songs[i].path);
      // coverStamp makes the browser load a picture again after it was changed.
      result[i] = { path: songs[i].path, added: songs[i].added, artist, cover: chosen?.file ? true : cover, chosen: Boolean(chosen?.file), coverStamp: chosen?.updated ?? 0 };
    }
  }));
  return { songs: result, playlists: store.playlists, theme: store.theme, version: store.version };
}

function folderPath(dir, folder) {
  if (folder && !folder.split('/').every(goodName)) throw new Refused(400, 'That folder name has characters Windows does not allow.');
  return path.join(dir, folder);
}

async function addSong(req, dir, folder, name) {
  if (!goodName(name) || !AUDIO.test(name)) throw new Refused(400, `${name} is not a music file Tidepool can play.`);
  const target = path.join(folderPath(dir, folder), name);
  if (fs.existsSync(target)) throw new Refused(409, `${name} is already there.`);
  await fs.promises.mkdir(path.dirname(target), { recursive: true });
  // Written under another name first, so the phone never downloads half a song.
  const part = path.join(path.dirname(target), `${crypto.randomUUID()}.part`);
  try {
    await pipeline(req, fs.createWriteStream(part, { flags: 'wx' }));
    await fs.promises.rename(part, target);
  } finally {
    await fs.promises.rm(part, { force: true });
  }
}

/** Node can only delete for good, so Windows moves the files to the Recycle Bin. */
// shortcut: a drive without a Recycle Bin (network, USB stick) deletes for good; warn first if someone keeps music there.
const toRecycleBin = (files) => new Promise((done) => {
  const script = `Add-Type -AssemblyName Microsoft.VisualBasic
    $files = ConvertFrom-Json ([Console]::In.ReadToEnd())
    foreach ($file in $files) { try { [Microsoft.VisualBasic.FileIO.FileSystem]::DeleteFile($file, 'OnlyErrorDialogs', 'SendToRecycleBin') } catch {} }`;
  const child = execFile('powershell.exe', ['-NoProfile', '-NonInteractive', '-Command', script], { windowsHide: true, timeout: 120_000 }, () => done());
  child.stdin.on('error', () => {}); // PowerShell didn't start; the files are still there, which deleteSongs reports
  // Plain ASCII, because PowerShell reads other letters with an old Windows code page.
  child.stdin.end(JSON.stringify(files).replace(/[\u0080-\uffff]/g, (c) => `\\u${c.charCodeAt(0).toString(16).padStart(4, '0')}`));
});

/** Playlists keep the names, so a song restored from the Recycle Bin is back in them. Returns the songs that could not be deleted. */
async function deleteSongs(dir, songs, recycle) {
  const files = Array.isArray(songs) && songs.length ? songs.map((song) => (typeof song === 'string' ? songFile(dir, song) : null)) : [null];
  if (files.includes(null)) throw new Refused(404, 'Song not found');
  await recycle(files.filter((file) => fs.existsSync(file)));
  return songs.filter((_, i) => fs.existsSync(files[i]));
}

/** What the panel can do with playlists. Each gets what the page sent. */
const changes = {
  create: (store, { name, songs }) => store.create(name, songs),
  rename: (store, { id, name }) => store.rename(id, name),
  delete: (store, { id }) => store.remove(id),
  add: (store, { id, songs }) => store.addSongs(id, songs),
  remove: (store, { id, songs }) => store.dropSongs(id, songs),
};

function createPanel(musicDir, code, phonePort, store, phone, recycle = toRecycleBin) {
  const dir = path.resolve(musicDir);
  const discord = openDiscord();
  return http.createServer(async (req, res) => {
    const json = (status, body) => res.writeHead(status, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' }).end(JSON.stringify(body));
    try {
      // Without these two checks, a website open in the browser could read the code or add files.
      const self = `127.0.0.1:${req.socket.localPort}`;
      if (req.headers.host !== self) throw new Refused(403, 'Not allowed');
      if (req.method !== 'GET' && req.headers.origin !== `http://${self}`) throw new Refused(403, 'Not allowed');

      const url = new URL(req.url, `http://${self}`);
      const ask = (name) => url.searchParams.get(name) ?? '';
      const route = `${req.method} ${url.pathname}`;
      if (req.method === 'GET' && Object.hasOwn(PAGES, url.pathname)) {
        const [file, type] = PAGES[url.pathname];
        const page = await fs.promises.readFile(path.join(__dirname, 'panel', file));
        res.writeHead(200, {
          'Content-Type': type,
          'Cache-Control': 'no-cache',
          'Content-Security-Policy': "default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; frame-ancestors 'none'",
        }).end(page);
      } else if (route === 'GET /library') {
        json(200, { ...(await library(dir, store)), dir, code, port: phonePort, addresses: addresses() });
      } else if (route === 'GET /state') {
        json(200, { version: store.version, phone: Date.now() - phone.phoneSeen < 15_000 });
      } else if (route === 'GET /file' || route === 'GET /cover') {
        const file = songFile(dir, ask('path'));
        if (!file) throw new Refused(404, 'Song not found');
        if (route === 'GET /file') return await sendSong(req, res, file);
        const chosen = store.cover(ask('path'))?.file;
        if (chosen) return res.writeHead(200, { 'Content-Type': 'image/jpeg', 'Cache-Control': 'max-age=600' }).end(await fs.promises.readFile(chosen));
        const picture = (await parseFile(file)).common.picture?.[0];
        if (!picture) throw new Refused(404, 'No cover');
        const type = /^image\/(jpeg|png|webp|gif)$/.test(picture.format) ? picture.format : 'image/jpeg';
        res.writeHead(200, { 'Content-Type': type, 'Cache-Control': 'max-age=600' }).end(picture.data);
      } else if (route === 'POST /add') {
        await addSong(req, dir, ask('folder'), ask('name'));
        json(200, {});
      } else if (route === 'POST /delete') {
        json(200, { kept: await deleteSongs(dir, (await readJson(req))?.songs, recycle) });
      } else if (route === 'POST /playlist') {
        const wanted = await readJson(req);
        if (!Object.hasOwn(changes, wanted?.do)) throw new Refused(400, 'Not understood');
        json(200, changes[wanted.do](store, wanted) ?? {});
      } else if (route === 'POST /cover') {
        if (!songFile(dir, ask('path'))) throw new Refused(404, 'Song not found');
        store.setCover(ask('path'), await readBody(req, 5_000_000), Math.max(Date.now(), (store.cover(ask('path'))?.updated ?? 0)));
        json(200, {});
      } else if (route === 'POST /discord') {
        discord.show(await readJson(req));
        json(200, {});
      } else if (route === 'POST /theme') {
        store.setTheme(ask('id'));
        json(200, {});
      } else {
        throw new Refused(404, 'Not found');
      }
    } catch (err) {
      if (res.headersSent) return res.destroy();
      const missing = err.code === 'ENOENT';
      if (!err.status && !missing) console.error(err.message);
      req.resume(); // let a refused upload finish, so the browser gets to read the reason
      json(err.status ?? (missing ? 404 : 500), { error: err.status ? err.message : missing ? 'That file is gone.' : 'Something went wrong on the PC.' });
    }
  });
}

module.exports = { createPanel };
