const { test } = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { openStore } = require('./store.js');

function temp(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'tidepool-store-'));
  t.after(() => fs.rmSync(dir, { recursive: true }));
  return dir;
}

test('the newest change wins, on either side', (t) => {
  const dir = temp(t);
  const store = openStore(dir);
  const list = (change) => ({ id: 'a', name: 'Run', songs: ['x.mp3'], updated: 1000, deleted: false, ...change });
  const theme = { id: 'kelp', updated: 5 };
  store.merge({ playlists: [list()], theme });
  assert.equal(store.theme, 'kelp');

  store.rename('a', 'Run fast');
  store.merge({ playlists: [list({ name: 'Old phone name', updated: 2000 })], theme });
  assert.equal(store.playlists[0].name, 'Run fast', 'an older phone change loses');

  const { updated } = store.playlists[0];
  while (Date.now() <= updated); // the next change has to be later
  store.merge({ playlists: [list({ name: 'Phone', updated: updated + 1 })], theme });
  assert.equal(store.playlists[0].name, 'Phone', 'a newer one wins');

  store.merge({ playlists: [list({ name: 'Future', updated: Date.now() + 1e9 })], theme });
  store.rename('a', 'Mine again');
  assert.equal(store.playlists[0].name, 'Mine again', 'a wrong clock cannot block later changes');

  store.remove('a');
  store.merge({ playlists: [list({ updated: 2000 })], theme });
  assert.deepEqual(store.playlists, [], 'deleted stays deleted');
  assert.deepEqual(openStore(dir).shared, store.shared, 'and it is all saved');
});

test('refuses nonsense and survives a damaged file', (t) => {
  const dir = temp(t);
  const store = openStore(dir);
  for (const bad of [null, {}, { playlists: [{ id: 'a' }] }, { playlists: [{ id: 'a', name: 'x', songs: [5] }] }]) {
    assert.throws(() => store.merge(bad), { status: 400 });
  }
  fs.writeFileSync(path.join(dir, 'store.json'), '{oops');
  t.mock.method(console, 'error', () => {});
  assert.deepEqual(openStore(dir).playlists, []);
  assert.equal(fs.readFileSync(path.join(dir, 'store.json.damaged'), 'utf8'), '{oops');
});
