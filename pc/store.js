// Playlists, chosen covers and the theme. Shared with the phone: for each one, the newest change wins.
const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');

/** An error whose message is meant for the person using Tidepool. */
class Refused extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}

async function readBody(req, limit) {
  const parts = [];
  let size = 0;
  for await (const part of req) {
    size += part.length;
    if (size > limit) throw new Refused(413, 'That is too big.');
    parts.push(part);
  }
  return Buffer.concat(parts);
}

async function readJson(req) {
  try {
    return JSON.parse((await readBody(req, 20_000_000)).toString());
  } catch (err) {
    throw err.status ? err : new Refused(400, 'Not understood');
  }
}

const isText = (value, max) => typeof value === 'string' && value.length > 0 && value.length <= max;
// A device with its clock ahead must not win every later change, so nothing can be newer than now.
const stamp = (value) => (Number.isFinite(value) ? Math.min(Math.max(Math.floor(value), 0), Date.now()) : 0);

function cleanPlaylist(p) {
  if (!isText(p?.id, 64) || !isText(p.name, 200) || !Array.isArray(p.songs) || !p.songs.every((s) => isText(s, 2000))) {
    throw new Refused(400, 'Not understood');
  }
  const deleted = p.deleted === true;
  return { id: p.id, name: p.name, songs: deleted ? [] : [...new Set(p.songs)], updated: stamp(p.updated), deleted };
}

function openStore(dir) {
  const file = path.join(dir, 'store.json');
  fs.mkdirSync(path.join(dir, 'covers'), { recursive: true });
  let data = { playlists: [], theme: { id: 'ink', updated: 0 }, covers: [] };
  if (fs.existsSync(file)) {
    try {
      data = { ...data, ...JSON.parse(fs.readFileSync(file, 'utf8')) };
    } catch {
      fs.copyFileSync(file, `${file}.damaged`);
      console.error(`The saved playlists could not be read. A copy was kept at ${file}.damaged`);
    }
  }
  let version = 0; // lets the panel notice changes made on the phone

  function commit(change) {
    const next = { ...data, ...change };
    fs.writeFileSync(`${file}.new`, JSON.stringify(next));
    fs.renameSync(`${file}.new`, file);
    data = next;
    version += 1;
  }

  const visible = () => data.playlists.filter((p) => !p.deleted);

  function edit(id, change) {
    const old = visible().find((p) => p.id === id);
    if (!old) throw new Refused(404, 'That playlist is gone.');
    const updated = Math.max(Date.now(), old.updated + 1);
    commit({ playlists: data.playlists.map((p) => (p === old ? { ...old, ...change(old), updated } : p)) });
  }

  function goodName(name, except) {
    const trimmed = typeof name === 'string' ? name.trim() : '';
    if (!trimmed) throw new Refused(400, 'Type a name first.');
    if (trimmed.length > 60) throw new Refused(400, 'That name is too long.');
    if (visible().some((p) => p.id !== except && p.name.toLowerCase() === trimmed.toLowerCase())) {
      throw new Refused(409, 'You already have a playlist with that name.');
    }
    return trimmed;
  }

  const paths = (songs) => {
    if (!Array.isArray(songs) || !songs.every((s) => isText(s, 2000))) throw new Refused(400, 'Not understood');
    return songs;
  };

  const coverFile = (song) => path.join(dir, 'covers', `${crypto.createHash('sha256').update(song).digest('hex')}.jpg`);
  const coverOf = (song) => data.covers.find((c) => c.path === song);

  return {
    get version() { return version; },
    get playlists() { return visible(); },
    get theme() { return data.theme.id; },
    /** What the phone needs to know, including which playlists were deleted. */
    get shared() { return { playlists: data.playlists, theme: data.theme, covers: data.covers }; },

    create(name, songs = []) {
      const playlist = { id: crypto.randomUUID(), name: goodName(name), songs: [...new Set(paths(songs))], updated: Date.now(), deleted: false };
      commit({ playlists: [...data.playlists, playlist] });
      return playlist;
    },
    rename: (id, name) => edit(id, () => ({ name: goodName(name, id) })),
    remove: (id) => edit(id, () => ({ songs: [], deleted: true })),
    addSongs: (id, songs) => edit(id, (p) => ({ songs: [...new Set([...p.songs, ...paths(songs)])] })),
    dropSongs: (id, songs) => edit(id, (p) => ({ songs: p.songs.filter((s) => !paths(songs).includes(s)) })),
    setTheme(id) {
      if (!/^[a-z]{1,20}$/.test(id)) throw new Refused(400, 'Not understood');
      commit({ theme: { id, updated: Math.max(Date.now(), data.theme.updated + 1) } });
    },

    /** Takes in the phone's playlists and theme, keeping whichever side changed last. */
    merge(phone) {
      if (!Array.isArray(phone?.playlists)) throw new Refused(400, 'Not understood');
      const merged = new Map(data.playlists.map((p) => [p.id, p]));
      let changed = false;
      for (const theirs of phone.playlists.map(cleanPlaylist)) {
        const ours = merged.get(theirs.id);
        if (ours && ours.updated >= theirs.updated) continue;
        merged.set(theirs.id, theirs);
        changed = true;
      }
      const theme = { id: phone.theme?.id, updated: stamp(phone.theme?.updated) };
      const newTheme = /^[a-z]{1,20}$/.test(theme.id) && theme.updated > data.theme.updated;
      if (changed || newTheme) commit({ playlists: [...merged.values()], theme: newTheme ? theme : data.theme });
    },

    /** The chosen cover of a song as { updated, file }, with file null if it went back to its own; undefined if never changed. */
    cover(song) {
      const chosen = coverOf(song);
      return chosen && { updated: chosen.updated, file: chosen.gone ? null : coverFile(song) };
    },
    /** Saves a JPEG as the cover, or goes back to the song's own cover with an empty one. */
    setCover(song, picture, when = Date.now()) {
      if (!isText(song, 2000)) throw new Refused(400, 'Not understood');
      const gone = picture.length === 0;
      if (!gone && picture.readUIntBE(0, Math.min(3, picture.length)) !== 0xffd8ff) throw new Refused(400, 'That is not a picture Tidepool can use.');
      const old = coverOf(song);
      const updated = stamp(when);
      if (old && old.updated >= updated) throw new Refused(409, 'There is a newer cover.');
      if (gone) fs.rmSync(coverFile(song), { force: true });
      else fs.writeFileSync(coverFile(song), picture);
      commit({ covers: [...data.covers.filter((c) => c !== old), { path: song, updated, gone }] });
      return updated;
    },
  };
}

module.exports = { Refused, openStore, readBody, readJson };
