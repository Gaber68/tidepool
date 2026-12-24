// Shows the song on your Discord profile. Discord on this PC listens on a named pipe for this.
const net = require('node:net');
const crypto = require('node:crypto');

// Tidepool's own number at discord.com/developers. It is public, not a password.
const APP_ID = '1585736590502797515';

const frame = (kind, data) => {
  const body = Buffer.from(JSON.stringify(data));
  const head = Buffer.alloc(8);
  head.writeInt32LE(kind, 0);
  head.writeInt32LE(body.length, 4);
  return Buffer.concat([head, body]);
};

// Discord refuses texts shorter than 2 or longer than 128 characters.
const text = (value) => String(value ?? '').slice(0, 128).padEnd(2, '\u200b');

/** What Discord gets for a song, or null to show nothing. Times are in seconds. */
function activityOf(song, now = Date.now()) {
  if (!song?.title) return null;
  const start = Math.round(now - (Number(song.position) || 0) * 1000);
  const length = Math.round((Number(song.length) || 0) * 1000);
  return {
    type: 2, // "Listening to"
    status_display_type: 2, // the song's name next to yours in the member list, instead of "Tidepool"
    details: text(song.title),
    state: text(song.artist || 'Unknown artist'),
    timestamps: length ? { start, end: start + length } : { start },
  };
}

function openDiscord(id = APP_ID, pipe = '\\\\?\\pipe\\discord-ipc-') {
  let socket = null;
  let ready = false;
  let wanted = null;

  const send = () => socket.write(frame(1, { cmd: 'SET_ACTIVITY', args: { pid: process.pid, activity: wanted }, nonce: crypto.randomUUID() }));

  function connect(number = 0) {
    const mine = socket = net.connect(pipe + number);
    let got = Buffer.alloc(0);
    let opened = false;
    mine.on('connect', () => { opened = true; mine.write(frame(0, { v: 1, client_id: id })); });
    mine.on('data', (part) => {
      got = Buffer.concat([got, part]);
      while (got.length >= 8 && got.length >= 8 + got.readInt32LE(4)) {
        const kind = got.readInt32LE(0);
        const body = got.subarray(8, 8 + got.readInt32LE(4));
        got = got.subarray(8 + body.length);
        if (kind === 3) mine.write(frame(4, JSON.parse(body))); // Discord checks that we are still here
        else if (kind === 1 && !ready) { ready = true; send(); }
      }
    });
    mine.on('error', () => {}); // Discord is closed; 'close' follows
    mine.on('close', () => {
      ready = false;
      socket = null;
      if (!opened && number < 9) connect(number + 1);
    });
  }

  return {
    // shortcut: if Discord is opened later, the song shows from the next play, pause or skip; add a timer if that annoys.
    show(song) {
      wanted = activityOf(song);
      if (ready) send();
      else if (!socket && wanted && id) connect();
    },
  };
}

module.exports = { activityOf, openDiscord };
