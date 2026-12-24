const { test } = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const http = require('node:http');
const os = require('node:os');
const path = require('node:path');
const { createPanel } = require('./panel.js');
const { openStore } = require('./store.js');

/** The smallest MP3 tag that holds an artist. */
function taggedSong(artist) {
  const text = Buffer.concat([Buffer.from([3]), Buffer.from(artist)]);
  const frame = Buffer.concat([Buffer.from('TPE1'), Buffer.from([0, 0, 0, text.length, 0, 0]), text]);
  return Buffer.concat([Buffer.from('ID3'), Buffer.from([3, 0, 0, 0, 0, 0, frame.length]), frame, Buffer.alloc(200)]);
}

test('panel', async (t) => {
  const base = fs.mkdtempSync(path.join(os.tmpdir(), 'tidepool-panel-'));
  const music = path.join(base, 'music');
  fs.mkdirSync(path.join(music, 'Evening'), { recursive: true });
  fs.writeFileSync(path.join(music, 'Evening', 'Žarek.mp3'), taggedSong('Ana'));
  fs.writeFileSync(path.join(base, 'outside.mp3'), 'private');
  const store = openStore(path.join(base, 'data'));
  const server = createPanel(music, 'CODE1234', 8787, store, { phoneSeen: 0 }, async (files) => files.filter((f) => !f.endsWith('busy.mp3')).forEach((f) => fs.rmSync(f)));
  await new Promise((done) => server.listen(0, '127.0.0.1', done));
  t.after(() => {
    server.close();
    fs.rmSync(base, { recursive: true });
  });
  const { port } = server.address();
  const origin = `http://127.0.0.1:${port}`;
  const post = (url, body, from = origin) => fetch(origin + url, { method: 'POST', body, headers: from ? { Origin: from } : {} });

  await t.test('lists songs with artist', async () => {
    const lib = await (await fetch(`${origin}/library`)).json();
    assert.deepEqual(lib.songs.map((s) => [s.path, s.artist, s.cover]), [['Evening/Žarek.mp3', 'Ana', false]]);
    assert.deepEqual([lib.playlists, lib.code], [[], 'CODE1234']);
  });

  await t.test('sends the part of a song the browser asks for', async () => {
    const url = `${origin}/file?path=${encodeURIComponent('Evening/Žarek.mp3')}`;
    const part = await fetch(url, { headers: { Range: 'bytes=0-2' } });
    assert.deepEqual([part.status, await part.text()], [206, 'ID3']);
    assert.equal((await fetch(url, { headers: { Range: 'bytes=99999-' } })).status, 416);
    assert.equal((await fetch(`${origin}/file?path=${encodeURIComponent('../outside.mp3')}`)).status, 404);
  });

  await t.test('adds songs without replacing or escaping', async () => {
    assert.equal((await post('/add?folder=New&name=a.mp3', 'one')).status, 200);
    assert.equal((await post('/add?folder=New&name=a.mp3', 'two')).status, 409);
    assert.equal(fs.readFileSync(path.join(music, 'New', 'a.mp3'), 'utf8'), 'one');
    for (const [folder, name] of [['..', 'x.mp3'], ['a/../..', 'x.mp3'], ['', '../x.mp3'], ['', 'x.exe'], ['', 'C:x.mp3'], ['', 'nul.mp3'], ['', '']]) {
      const answer = await post(`/add?${new URLSearchParams({ folder, name })}`, 'bad');
      assert.equal(answer.status, 400, `${folder}|${name}`);
    }
    assert.deepEqual(fs.readdirSync(path.join(music, 'New')), ['a.mp3'], 'no .part left behind');
    assert.deepEqual(fs.readdirSync(base).sort(), ['data', 'music', 'outside.mp3']);
  });

  await t.test('changes playlists', async () => {
    const change = async (body) => { const r = await post('/playlist', JSON.stringify(body)); return [r.status, await r.json()]; };
    const [status, gym] = await change({ do: 'create', name: ' Gym ', songs: ['Evening/Žarek.mp3'] });
    assert.deepEqual([status, gym.name], [200, 'Gym']);
    assert.equal((await change({ do: 'create', name: 'gym' }))[0], 409);
    assert.equal((await change({ do: 'create', name: ' ' }))[0], 400);
    assert.equal((await change({ do: 'constructor' }))[0], 400);
    assert.equal((await change({ do: 'rename', id: gym.id, name: 'GYM' }))[0], 200);
    assert.equal((await change({ do: 'add', id: gym.id, songs: ['New/a.mp3', 'New/a.mp3'] }))[0], 200);
    assert.equal((await change({ do: 'remove', id: gym.id, songs: ['Evening/Žarek.mp3'] }))[0], 200);
    const { playlists } = await (await fetch(`${origin}/library`)).json();
    assert.deepEqual(playlists.map((p) => [p.name, p.songs]), [['GYM', ['New/a.mp3']]]);
    assert.equal((await change({ do: 'delete', id: gym.id }))[0], 200);
    assert.equal((await change({ do: 'rename', id: gym.id, name: 'x' }))[0], 404);
    assert.ok(fs.existsSync(path.join(music, 'New', 'a.mp3')), 'deleting a playlist keeps its songs');
  });

  await t.test('deletes only songs in the music folder', async () => {
    const remove = async (songs) => { const r = await post('/delete', JSON.stringify({ songs })); return [r.status, (await r.json()).kept]; };
    for (const name of ['b.mp3', 'busy.mp3', 'notes.txt']) fs.writeFileSync(path.join(music, 'New', name), 'x');
    for (const bad of [['New/b.mp3', '../outside.mp3'], ['New/notes.txt'], ['New'], [5], [], null]) assert.equal((await remove(bad))[0], 404, JSON.stringify(bad));
    assert.ok(fs.existsSync(path.join(music, 'New', 'b.mp3')), 'one bad name deletes nothing');
    assert.deepEqual(await remove(['New/b.mp3', 'New/busy.mp3', 'New/already gone.mp3']), [200, ['New/busy.mp3']]);
    assert.deepEqual(fs.readdirSync(path.join(music, 'New')).sort(), ['a.mp3', 'busy.mp3', 'notes.txt']);
  });

  await t.test('changes covers', async () => {
    const url = `/cover?path=${encodeURIComponent('Evening/Žarek.mp3')}`;
    const jpeg = Buffer.from([0xff, 0xd8, 0xff, 1, 2]);
    assert.equal((await fetch(origin + url)).status, 404);
    assert.equal((await post(url, 'not a picture')).status, 400);
    assert.equal((await post('/cover?path=..%2Foutside.mp3', jpeg)).status, 404);
    assert.equal((await post(url, jpeg)).status, 200);
    assert.deepEqual(Buffer.from(await (await fetch(origin + url)).arrayBuffer()), jpeg);
    await new Promise((done) => setTimeout(done, 5));
    assert.equal((await post(url, '')).status, 200);
    assert.equal((await fetch(origin + url)).status, 404, 'back to its own cover, which it has none of');
  });

  await t.test('refuses other websites', async () => {
    assert.equal((await post('/theme?id=evil', '', 'http://evil.example')).status, 403);
    assert.equal((await post('/theme?id=evil', '', null)).status, 403);
    const status = await new Promise((done, fail) => {
      http.get({ port, host: '127.0.0.1', path: '/library', headers: { Host: 'evil.example' } }, (res) => done(res.resume().statusCode)).on('error', fail);
    });
    assert.equal(status, 403);
    assert.equal(store.theme, 'ink');
  });
});
