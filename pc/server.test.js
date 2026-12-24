const { test } = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { createServer } = require('./server.js');
const { openStore } = require('./store.js');

test('shares only audio inside the folder, and only with the code', async (t) => {
  const base = fs.mkdtempSync(path.join(os.tmpdir(), 'tidepool-'));
  const music = path.join(base, 'music');
  fs.mkdirSync(path.join(music, 'Road trip'), { recursive: true });
  fs.writeFileSync(path.join(music, 'Road trip', 'Čaj & sun+1.mp3'), 'song-bytes');
  fs.writeFileSync(path.join(music, 'notes.txt'), 'private');
  fs.writeFileSync(path.join(base, 'outside.mp3'), 'private');

  const server = createServer(music, 'GOODCODE', openStore(path.join(base, 'data')));
  await new Promise((done) => server.listen(0, '127.0.0.1', done));
  t.after(() => {
    server.close();
    fs.rmSync(base, { recursive: true });
  });
  const get = (url, code = 'GOODCODE') =>
    fetch(`http://127.0.0.1:${server.address().port}${url}`, { headers: { 'X-Code': code } });
  const file = (p) => get(`/file?path=${encodeURIComponent(p)}`);

  assert.equal((await get('/songs', 'BADCODE')).status, 401);
  assert.equal((await fetch(`http://127.0.0.1:${server.address().port}/sync`, { method: 'POST', body: '{"playlists":[]}' })).status, 401);
  assert.equal(await (await get('/songs')).text(), '10\tRoad trip/Čaj & sun+1.mp3');
  assert.equal(await (await file('Road trip/Čaj & sun+1.mp3')).text(), 'song-bytes');
  for (const bad of ['../outside.mp3', path.join(base, 'outside.mp3'), 'notes.txt', 'gone.mp3', '']) {
    assert.equal((await file(bad)).status, 404, bad);
  }
});
