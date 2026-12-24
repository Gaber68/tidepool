const { test } = require('node:test');
const assert = require('node:assert');
const net = require('node:net');
const { activityOf, openDiscord } = require('./discord.js');

test('describes a song', () => {
  assert.equal(activityOf(null), null);
  const { details, state, timestamps } = activityOf({ title: 'X', artist: 'a'.repeat(200), position: 10, length: 60 }, 100_000);
  assert.deepEqual([details.length, state.length, timestamps], [2, 128, { start: 90_000, end: 150_000 }]);
});

test('talks to Discord', { timeout: 5000 }, async (t) => {
  const pipe = `\\\\?\\pipe\\tidepool-test-${process.pid}-`;
  const seen = [];
  let more = () => {};
  const discord = net.createServer((socket) => {
    t.after(() => socket.destroy());
    socket.on('error', () => {});
    socket.on('data', (data) => {
      for (let at = 0; at < data.length; at += 8 + data.readInt32LE(at + 4)) {
        const message = JSON.parse(data.subarray(at + 8, at + 8 + data.readInt32LE(at + 4)));
        seen.push(message);
        if (message.client_id) {
          const body = Buffer.from('{"evt":"READY"}');
          const head = Buffer.from([1, 0, 0, 0, body.length, 0, 0, 0]);
          socket.write(head.subarray(0, 5)); // in pieces, as a pipe may deliver it
          setTimeout(() => socket.write(Buffer.concat([head.subarray(5), body])), 20);
        }
      }
      more();
    });
  });
  await new Promise((done) => discord.listen(`${pipe}2`, done)); // 0 and 1 are missing, so it has to look further
  t.after(() => discord.close());
  const until = async (count) => { while (seen.length < count) await new Promise((done) => { more = done; }); };

  const link = openDiscord('123', pipe);
  link.show({ title: 'First' });
  link.show({ title: 'Žarek', artist: 'Ana' }); // before Discord is ready, only the newest counts
  await until(2);
  link.show(null);
  await until(3);
  assert.equal(seen[0].client_id, '123');
  assert.deepEqual([seen[1].cmd, seen[1].args.activity.details, seen[1].args.activity.type], ['SET_ACTIVITY', 'Žarek', 2]);
  assert.equal(seen[2].args.activity, null);
});
