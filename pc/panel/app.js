'use strict';
const $ = (id) => document.getElementById(id);
const audio = new Audio();
const calm = matchMedia('(prefers-reduced-motion: reduce)');
const alphabet = new Intl.Collator(undefined, { numeric: true, sensitivity: 'base' });

let songs = [];
let folders = [];
let playlists = [];
let view = 'all'; // 'all', 'playlist:' and its id, or 'folder:' and its name
let version = null;
let order = localStorage.order ?? 'name';
let queue = [];
let current = null;

function el(tag, props = {}, ...children) {
  const node = Object.assign(document.createElement(tag), props);
  node.append(...children);
  return node;
}

let toastTimer;
function toast(text) {
  $('toast').textContent = text;
  $('toast').classList.add('show');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => $('toast').classList.remove('show'), 4500);
}

const post = (url, data) => call(url, { method: 'POST', body: JSON.stringify(data) });

/** Runs something that can fail, and says why if it does. */
const attempt = (work) => async (...args) => {
  try {
    await work(...args);
  } catch (error) {
    toast(error.message);
  }
};

async function call(url, options) {
  const answer = await fetch(url, options).catch(() => {
    throw new Error("Tidepool isn't running. Double-click Start Tidepool.cmd again.");
  });
  const body = await answer.json();
  if (!answer.ok) throw new Error(body.error);
  return body;
}

// ---- Songs ----

async function load() {
  const library = await call('/library');
  const luck = new Map(songs.map((s) => [s.path, s.luck]));
  songs = library.songs.map((s) => {
    const slash = s.path.lastIndexOf('/');
    return {
      ...s,
      folder: s.path.slice(0, Math.max(slash, 0)),
      title: s.path.slice(slash + 1, s.path.lastIndexOf('.')),
      luck: luck.get(s.path) ?? Math.random(),
    };
  });
  folders = [...new Set(songs.map((s) => s.folder).filter(Boolean))].sort(alphabet.compare);
  playlists = library.playlists;
  version = library.version;
  if (view !== 'all' && !playlist() && !folders.includes(folder())) view = 'all';
  if (current) current = songs.find((s) => s.path === current.path) ?? current;
  useTheme(library.theme);
  secrets = { address: library.addresses.map((a) => a.address).join('\n') || 'No network', code: library.code };
  drawSecrets();
  $('empty').dataset.dir = library.dir;
  draw();
}

// ---- The address and code, which can be hidden ----

let secrets = { address: '', code: '' };
const hidden = { address: true, code: true, ...JSON.parse(localStorage.hidden ?? '{}') };
function drawSecrets() {
  for (const button of document.querySelectorAll('.eye')) {
    const key = button.dataset.hides;
    $(key).textContent = hidden[key] ? '••••••••' : secrets[key];
    button.classList.toggle('off', Boolean(hidden[key]));
    button.setAttribute('aria-label', `${hidden[key] ? 'Show' : 'Hide'} ${key === 'code' ? 'code' : 'PC address'}`);
    button.onclick = () => {
      hidden[key] = !hidden[key];
      localStorage.hidden = JSON.stringify(hidden);
      drawSecrets();
    };
  }
}

const playlist = () => playlists.find((p) => `playlist:${p.id}` === view);
const folder = () => (view.startsWith('folder:') ? view.slice(7) : null);
const pretty = (name) => name.replaceAll('/', ' / ');

const byName = (a, b) => alphabet.compare(a.title, b.title) || alphabet.compare(a.path, b.path);
const orders = {
  name: byName,
  artist: (a, b) => !a.artist - !b.artist || alphabet.compare(a.artist, b.artist) || byName(a, b),
  added: (a, b) => b.added - a.added || byName(a, b),
  random: (a, b) => a.luck - b.luck,
};

function shown() {
  const wanted = $('search').value.trim().toLowerCase();
  const list = playlist();
  // In a playlist, "date added" means added to that playlist, newest first.
  const place = list && new Map(list.songs.map((path, i) => [path, i]));
  const compare = list && order === 'added' ? (a, b) => place.get(b.path) - place.get(a.path) : orders[order];
  return songs
    .filter((s) => (list ? place.has(s.path) : view === 'all' || s.folder === folder()) && `${s.title}\n${s.artist}`.toLowerCase().includes(wanted))
    .sort(compare);
}

const coverOf = (song) => `/cover?path=${encodeURIComponent(song.path)}&v=${song.coverStamp}`;

function art(song) {
  const box = el('div', { className: 'art', textContent: song ? [...song.title][0]?.toUpperCase() ?? '' : '' });
  if (song?.cover) box.append(el('img', { src: coverOf(song), alt: '', loading: 'lazy' }));
  return box;
}

// ---- Selecting songs to delete ----

let selecting = false;
const selected = new Set();
const countOf = (list) => (list.length === 1 ? '1 song' : `${list.length} songs`);
/** Only what is in view, so nothing you can't see gets deleted. */
const chosen = () => shown().filter((s) => selected.has(s.path));
function drawSelection(list = shown()) {
  const picked = list.filter((s) => selected.has(s.path));
  $('count').textContent = selecting ? `${picked.length} of ${list.length} selected` : countOf(list);
  for (const id of ['play-all', 'add', 'select']) $(id).hidden = selecting;
  for (const id of ['select-all', 'delete-songs', 'select-done']) $(id).hidden = !selecting;
  $('rename').hidden = $('delete').hidden = selecting || !playlist();
  $('play-all').disabled = $('select').disabled = !list.length;
  $('delete-songs').disabled = !picked.length;
  $('select-all').textContent = picked.length === list.length ? 'Select none' : 'Select all';
  document.body.classList.toggle('selecting', selecting);
  for (const row of $('songs').children) {
    if (selecting) row.firstChild.setAttribute('aria-pressed', selected.has(row.dataset.path));
    else row.firstChild.removeAttribute('aria-pressed');
  }
}
function select(on) {
  selecting = on;
  selected.clear();
  drawSelection();
}
$('select').onclick = () => select(true);
$('select-done').onclick = () => select(false);
$('select-all').onclick = () => {
  const list = shown();
  const all = chosen().length < list.length;
  selected.clear();
  if (all) for (const song of list) selected.add(song.path);
  drawSelection(list);
};
$('delete-songs').onclick = () => askDelete(chosen());

function askDelete(list) {
  $('confirm-title').textContent = `Delete ${list.length === 1 ? list[0].title : countOf(list)}?`;
  $('confirm-text').textContent = `This also removes ${list.length === 1 ? 'it' : 'them'} from your music folder. You can still get ${list.length === 1 ? 'it' : 'them'} back from the Recycle Bin. Copies on your phone stay.`;
  $('confirm-yes').onclick = attempt(async () => {
    $('confirm').close();
    const paths = list.map((s) => s.path);
    queue = queue.filter((s) => !paths.includes(s.path) || s === current);
    if (paths.includes(current?.path)) stop();
    toast(`Deleting ${countOf(list)}…`);
    const { kept } = await post('/delete', { songs: paths });
    select(false);
    await load();
    toast(kept.length ? `${countOf(kept)} could not be deleted. Another program may be using ${kept.length === 1 ? 'it' : 'them'}.` : `Moved ${countOf(list)} to the Recycle Bin`);
  });
  $('confirm').showModal();
}

function draw(animate = false) {
  const list = shown();
  const mine = playlist();
  $('name').textContent = mine?.name ?? pretty(folder() ?? 'All songs');
  if (!list.length) selecting = false;

  const shelf = (key, name) => {
    const button = el('button', { textContent: name });
    if (key === view) button.setAttribute('aria-current', 'true');
    button.onclick = () => { view = key; $('songs').scrollTop = 0; draw(true); };
    return el('li', {}, button);
  };
  $('shelves').replaceChildren(
    el('ul', {}, shelf('all', 'All songs')),
    ...(playlists.length ? [el('h2', { textContent: 'Playlists' }), el('ul', {}, ...playlists.map((p) => shelf(`playlist:${p.id}`, p.name)))] : []),
    ...(folders.length ? [el('h2', { textContent: 'Folders' }), el('ul', {}, ...folders.map((f) => shelf(`folder:${f}`, pretty(f))))] : []),
  );

  $('songs').replaceChildren(...list.map((song, i) => {
    const button = el('button', { className: 'row' }, art(song),
      el('span', {}, el('strong', { textContent: song.title }), el('small', { textContent: song.artist || 'Unknown artist' })),
      el('span', { className: 'bars' }, el('i'), el('i'), el('i')));
    button.onclick = () => {
      if (selecting) {
        if (!selected.delete(song.path)) selected.add(song.path);
        drawSelection();
      } else if (song.path === current?.path) expand(true);
      else start(shown(), song);
    };
    const more = el('button', { className: 'more', textContent: '⋮' });
    more.setAttribute('aria-label', `Options for ${song.title}`);
    more.onclick = () => openMenu(song, more);
    const row = el('li', {}, button, more);
    row.dataset.path = song.path;
    if (animate && i < 20) {
      row.className = 'enter';
      row.style.animationDelay = `${i * 25}ms`;
    }
    return row;
  }));
  markPlaying();
  drawSelection(list);

  $('empty').hidden = list.length > 0;
  $('empty').textContent = $('search').value.trim() ? 'Nothing matches your search.'
    : mine ? 'This playlist is empty. Click "Add songs".'
    : `No songs here yet. Drag music files into this window, or put them in ${$('empty').dataset.dir}.`;
}

function drawOrder() {
  for (const button of $('orders').querySelectorAll('button')) {
    const on = button.dataset.order === order;
    button.setAttribute('aria-pressed', on);
    if (on) {
      $('thumb').style.width = `${button.offsetWidth}px`;
      $('thumb').style.transform = `translateX(${button.offsetLeft}px)`;
    }
  }
}

$('orders').onclick = (event) => {
  const chosen = event.target.dataset.order;
  if (!chosen) return;
  order = localStorage.order = chosen;
  if (order === 'random') for (const song of songs) song.luck = Math.random();
  drawOrder();
  draw(true);
};
$('search').oninput = () => draw();

// ---- Playing ----

function markPlaying() {
  for (const row of $('songs').children) row.classList.toggle('playing', row.dataset.path === current?.path);
}

function start(list, song) {
  queue = list;
  current = song;
  audio.src = `/file?path=${encodeURIComponent(song.path)}`;
  $('title').textContent = song.title;
  $('artist').textContent = song.artist || 'Unknown artist';
  $('cover').replaceChildren(art(song));
  document.title = `${song.title} - ${song.artist || 'Tidepool'}`;
  markPlaying();
  resume();
  tellWindow();
  sendCover();
  if ('mediaSession' in navigator) {
    navigator.mediaSession.metadata = new MediaMetadata({
      title: song.title,
      artist: song.artist,
      artwork: song.cover ? [{ src: location.origin + coverOf(song) }] : [],
    });
  }
}

/** Lets go of the song, because Windows can't delete a file that is being read. */
function stop() {
  current = null;
  queue = [];
  audio.removeAttribute('src');
  audio.load();
  document.body.classList.remove('moving');
  $('toggle').setAttribute('aria-label', 'Play');
  $('title').textContent = 'Nothing playing';
  $('artist').textContent = 'Pick a song';
  $('cover').replaceChildren(art(null));
  document.title = 'Tidepool';
  if ('mediaSession' in navigator) navigator.mediaSession.metadata = null;
  drawTime();
  ripple();
  tellWindow();
  app?.postMessage({ cover: '' });
}

// A new song interrupts the one still loading, which rejects play(). Real failures arrive at audio.onerror.
const resume = () => audio.play().catch(() => {});

function skip(step) {
  const i = queue.findIndex((s) => s.path === current?.path) + step;
  if (step < 0 && (audio.currentTime > 3 || i < 0)) audio.currentTime = 0;
  else if (queue[i]) start(queue, queue[i]);
}

function toggle() {
  if (!current) {
    const list = shown();
    if (list.length) start(list, list[0]);
  } else if (audio.paused) resume();
  else audio.pause();
}

const clock = (s) => `${Math.floor(s / 60)}:${String(Math.floor(s % 60)).padStart(2, '0')}`;
let seeking = false;
function drawTime() {
  if (document.hidden) return;
  const length = Number.isFinite(audio.duration) ? audio.duration : 0;
  $('seek').disabled = !length;
  $('seek').max = length;
  if (!seeking) $('seek').value = audio.currentTime;
  $('now').textContent = clock(seeking ? Number($('seek').value) : audio.currentTime);
  $('length').textContent = clock(length);
}
audio.ontimeupdate = audio.ondurationchange = audio.onseeked = drawTime;
document.addEventListener('visibilitychange', drawTime);
audio.onended = () => skip(1);
audio.onplay = audio.onpause = () => {
  document.body.classList.toggle('moving', !audio.paused);
  $('toggle').setAttribute('aria-label', audio.paused ? 'Play' : 'Pause');
  ripple();
  tellWindow();
};
audio.onerror = () => {
  if (!current) return;
  document.body.classList.remove('moving');
  toast(`Can't play ${current.title}. The file may be damaged or gone.`);
};
$('seek').oninput = () => { seeking = true; drawTime(); };
$('seek').onchange = () => { audio.currentTime = $('seek').value; seeking = false; };

let volume = Math.round(Number(localStorage.volume ?? 1) * 100);
let beforeMute = volume || 50;
function setVolume(wanted) {
  volume = Math.min(100, Math.max(0, Math.round(wanted)));
  if (volume) beforeMute = volume;
  audio.volume = localStorage.volume = volume / 100;
  $('volume').value = volume;
  $('percent').textContent = `${volume}%`;
  $('mute').className = volume === 0 ? 'off' : volume < 50 ? 'low' : '';
  $('mute').setAttribute('aria-label', volume ? 'Mute' : 'Unmute');
  tellWindow();
}
$('volume').oninput = () => setVolume($('volume').valueAsNumber);
$('mute').onclick = () => setVolume(volume ? 0 : beforeMute);
document.querySelector('.volume').addEventListener('wheel', (event) => {
  event.preventDefault();
  setVolume(volume - Math.sign(event.deltaY) * 5);
}, { passive: false });
$('toggle').onclick = toggle;
$('next').onclick = () => skip(1);
$('previous').onclick = () => skip(-1);
$('play-all').onclick = () => { const list = shown(); start(list, list[0]); };
if ('mediaSession' in navigator) {
  const keys = { play: resume, pause: () => audio.pause(), nexttrack: () => skip(1), previoustrack: () => skip(-1) };
  for (const [key, action] of Object.entries(keys)) navigator.mediaSession.setActionHandler(key, action);
}

// ---- Tidepool's own window (window/Tidepool.cs): the picture and buttons when you hover the taskbar icon ----

const app = window.chrome?.webview;
function tellWindow() {
  app?.postMessage({ title: current?.title ?? 'Tidepool', artist: current ? current.artist || 'Unknown artist' : 'Nothing playing', playing: !audio.paused, volume, glass: effects.preview, color: themes[theme ?? 'ink'][4] });
}
async function sendCover() {
  if (!app) return;
  const song = current;
  let cover = '';
  if (song.cover) {
    const picture = el('img', { src: coverOf(song) });
    const canvas = el('canvas', { width: 240, height: 240 });
    try {
      await picture.decode();
      const from = Math.min(picture.naturalWidth, picture.naturalHeight);
      canvas.getContext('2d').drawImage(picture, (picture.naturalWidth - from) / 2, (picture.naturalHeight - from) / 2, from, from, 0, 0, 240, 240);
      cover = canvas.toDataURL('image/jpeg');
    } catch {
      // The rings are shown instead of a picture that can't be opened.
    }
  }
  if (song === current) app.postMessage({ cover });
}
app?.addEventListener('message', ({ data }) => {
  ({ previous: () => skip(-1), toggle, next: () => skip(1), quieter: () => setVolume(volume - 10), louder: () => setVolume(volume + 10) })[data]?.();
});

// ---- Discord ----

let discordTimer;
let onDiscord = false;
function tellDiscord() {
  clearTimeout(discordTimer);
  // Skipping quickly through songs sends only the last one, because Discord limits how often it can change.
  discordTimer = setTimeout(() => {
    const song = effects.discord && current && !audio.paused ? { title: current.title, artist: current.artist, position: audio.currentTime, length: Number.isFinite(audio.duration) ? audio.duration : 0 } : null;
    if (!song && !onDiscord) return;
    onDiscord = Boolean(song);
    post('/discord', song).catch(() => {}); // the music matters more
  }, 1000);
}
for (const event of ['playing', 'pause', 'seeked', 'emptied']) audio.addEventListener(event, tellDiscord);

// ---- The player on the whole window ----

function expand(on) {
  document.body.classList.toggle('full', on);
  $(on ? 'shrink' : 'cover').focus({ preventScroll: true });
  drawRipples();
}
$('cover').onclick = () => expand(!document.body.classList.contains('full'));
$('shrink').onclick = () => expand(false);
addEventListener('keydown', (event) => {
  if (event.key !== 'Escape' || document.querySelector('dialog[open], :popover-open')) return;
  if (document.body.classList.contains('full')) expand(false);
  else if (selecting) select(false);
});

// ---- Adding songs and playlists ----

let adding = false;
async function addFiles(files) {
  if (adding || !files.length) return;
  adding = true;
  const list = playlist();
  const into = folder() ?? '';
  const added = [];
  const problems = [];
  for (const [i, file] of files.entries()) {
    toast(`Adding ${i + 1} of ${files.length}…`);
    try {
      await call(`/add?${new URLSearchParams({ folder: into, name: file.name })}`, { method: 'POST', body: file });
      added.push(into ? `${into}/${file.name}` : file.name);
    } catch (error) {
      problems.push(error.message);
    }
  }
  adding = false;
  const failed = problems.length;
  try {
    if (list && added.length) await post('/playlist', { do: 'add', id: list.id, songs: added });
    await load();
  } catch (error) {
    problems.push(error.message);
  }
  if (!problems.length) toast(added.length === 1 ? 'Added 1 song' : `Added ${added.length} songs`);
  else toast(problems.length === 1 ? problems[0] : `${failed} files were not added. ${problems[0]}`);
}
$('files').onchange = () => { addFiles([...$('files').files]); $('files').value = ''; };
$('add').onclick = () => {
  const list = playlist();
  if (!list) return $('files').click();
  pick({
    title: `Add songs to ${list.name}`,
    items: [...songs].sort(byName).map((s) => ({ name: s.title, note: s.artist, on: list.songs.includes(s.path), set: (on) => post('/playlist', { do: on ? 'add' : 'remove', id: list.id, songs: [s.path] }) })),
    extra: 'From files…',
    onExtra: () => { $('picker').close(); $('files').click(); },
  });
};

const hasFiles = (event) => event.dataTransfer?.types.includes('Files');
addEventListener('dragover', (event) => {
  if (!hasFiles(event)) return;
  event.preventDefault();
  $('drop').hidden = false;
  $('drop').firstElementChild.textContent = view === 'all' ? 'Drop to add songs' : `Drop to add to ${$('name').textContent}`;
});
addEventListener('dragleave', (event) => { if (!event.relatedTarget) $('drop').hidden = true; });
addEventListener('drop', (event) => {
  if (!hasFiles(event)) return;
  event.preventDefault();
  $('drop').hidden = true;
  addFiles([...event.dataTransfer.files]);
});

for (const button of document.querySelectorAll('[data-close]')) button.onclick = () => button.closest('dialog').close();

let saveName;
function askName(title, start, save) {
  $('naming-title').textContent = title;
  $('naming-name').value = start;
  saveName = save;
  $('naming').showModal();
  $('naming-name').select();
}
$('naming').querySelector('form').onsubmit = attempt(async (event) => {
  event.preventDefault();
  await saveName($('naming-name').value);
  $('naming').close();
  await load();
});
async function create(name, paths = []) {
  const made = await post('/playlist', { do: 'create', name, songs: paths });
  if (!paths.length) view = `playlist:${made.id}`;
}
$('new').onclick = () => askName('New playlist', '', (name) => create(name));
$('rename').onclick = () => {
  const { id, name } = playlist();
  askName('Rename playlist', name, (wanted) => post('/playlist', { do: 'rename', id, name: wanted }));
};
$('delete').onclick = () => {
  const { id, name } = playlist();
  $('confirm-title').textContent = `Delete ${name}?`;
  $('confirm-text').textContent = 'Its songs stay on your PC and your phone.';
  $('confirm-yes').onclick = attempt(async () => {
    $('confirm').close();
    await post('/playlist', { do: 'delete', id });
    await load();
  });
  $('confirm').showModal();
};

/** A list with tick boxes. Every tick is saved right away. */
function pick({ title, items, extra = '', onExtra }) {
  $('picker-title').textContent = title;
  $('picker-extra').textContent = extra;
  $('picker-extra').onclick = onExtra;
  const search = $('picker-search');
  search.value = '';
  search.oninput = () => {
    const wanted = search.value.trim().toLowerCase();
    $('picker-list').replaceChildren(...items.filter((i) => `${i.name}\n${i.note ?? ''}`.toLowerCase().includes(wanted)).map((item) => {
      const box = el('input', { type: 'checkbox', checked: item.on });
      box.onchange = attempt(async () => {
        box.disabled = true;
        try {
          await item.set(box.checked);
          item.on = box.checked;
        } finally {
          box.checked = item.on;
          box.disabled = false;
        }
      });
      return el('li', {}, el('label', {}, box, el('span', {}, item.name, el('small', { textContent: item.note ?? '' }))));
    }));
  };
  search.oninput();
  $('picker').showModal();
}
$('picker').onclose = () => refresh();

function openMenu(song, button) {
  const list = playlist();
  const item = (text, action) => {
    const entry = el('button', { textContent: text });
    entry.onclick = attempt(async () => { $('menu').hidePopover(); await action(); });
    return entry;
  };
  $('menu').replaceChildren(
    item('Add to a playlist', () => pick({
      title: `Add ${song.title} to`,
      items: playlists.map((p) => ({ name: p.name, on: p.songs.includes(song.path), set: (on) => post('/playlist', { do: on ? 'add' : 'remove', id: p.id, songs: [song.path] }) })),
      extra: 'New playlist',
      onExtra: () => { $('picker').close(); askName('New playlist', '', (name) => create(name, [song.path])); },
    })),
    ...(list ? [item('Remove from this playlist', async () => { await post('/playlist', { do: 'remove', id: list.id, songs: [song.path] }); await load(); })] : []),
    item('Choose a cover', () => { covering = song; $('picture').click(); }),
    ...(song.chosen ? [item('Use the original cover', () => saveCover(song, null))] : []),
    item('Delete from PC', () => askDelete([song])),
  );
  $('menu').showPopover();
  const at = button.getBoundingClientRect();
  $('menu').style.left = `${at.right - $('menu').offsetWidth}px`;
  $('menu').style.top = `${Math.min(at.bottom + 4, innerHeight - $('menu').offsetHeight - 12)}px`;
}

// ---- Covers ----

let covering;
$('picture').onchange = attempt(async () => {
  const [file] = $('picture').files;
  $('picture').value = '';
  if (!file) return;
  const picture = await createImageBitmap(file).catch(() => { throw new Error('That picture could not be opened.'); });
  // Cut to a square and made small, so it is quick to send to the phone.
  const from = Math.min(picture.width, picture.height);
  const size = Math.min(from, 800);
  const canvas = el('canvas', { width: size, height: size });
  const g = canvas.getContext('2d');
  g.fillRect(0, 0, size, size);
  g.drawImage(picture, (picture.width - from) / 2, (picture.height - from) / 2, from, from, 0, 0, size, size);
  await saveCover(covering, await new Promise((done) => canvas.toBlob(done, 'image/jpeg', 0.88)));
});
async function saveCover(song, picture) {
  await call(`/cover?${new URLSearchParams({ path: song.path })}`, { method: 'POST', body: picture });
  await load();
  if (current?.path === song.path) { $('cover').replaceChildren(art(current)); sendCover(); }
}

// ---- Settings ----
// The same themes as in the phone app's Theme.kt: background, panel, accent, ripples.

const themes = {
  ink: ['Ink', '#000000', '#1a1a1a', '#ffffff', '#ffffff'],
  abyss: ['Abyss', '#030a16', '#0f1c30', '#8ec5ff', '#4f9dff'],
  lagoon: ['Lagoon', '#020d0e', '#0c2224', '#8debe3', '#2cc9bd'],
  kelp: ['Kelp', '#030d07', '#102116', '#9be8b0', '#46c46e'],
  amber: ['Amber', '#100a00', '#271b06', '#ffd27a', '#ffb020'],
  coral: ['Coral', '#120504', '#2a1210', '#ffa38f', '#ff6b4f'],
  anemone: ['Anemone', '#12040c', '#2b1020', '#ffb0d9', '#ff5fae'],
  urchin: ['Urchin', '#0a0514', '#1d1230', '#cdb2ff', '#9a66ff'],
};
let theme = null;
function useTheme(id) {
  if (!themes[id]) id = 'ink';
  if (theme === id) return;
  theme = id;
  const [, background, panel, accent] = themes[id];
  const { style } = document.documentElement;
  style.setProperty('--black', background);
  style.setProperty('--panel', panel);
  style.setProperty('--accent', accent);
  $('themes').replaceChildren(...Object.entries(themes).map(([key, [name, back, , front]]) => {
    const dot = el('i');
    dot.style.background = back;
    dot.style.color = front;
    const button = el('button', {}, dot, name);
    button.setAttribute('aria-pressed', key === id);
    button.onclick = attempt(async () => {
      useTheme(key);
      [...$('themes').children][Object.keys(themes).indexOf(key)].focus();
      await call(`/theme?id=${key}`, { method: 'POST' });
    });
    return button;
  }));
  drawRipples();
  tellWindow();
}

// If Windows asks for less motion, these start switched off.
const effects = { glass: true, preview: true, discord: false, ripples: !calm.matches, motion: !calm.matches, ...JSON.parse(localStorage.effects ?? '{}') };
function useEffects() {
  document.body.classList.toggle('plain', !effects.glass);
  document.body.classList.toggle('still', !effects.motion);
  ripple();
  tellWindow();
  tellDiscord();
}
for (const box of document.querySelectorAll('[data-effect]')) {
  box.checked = effects[box.dataset.effect];
  box.onchange = () => {
    effects[box.dataset.effect] = box.checked;
    localStorage.effects = JSON.stringify(effects);
    useEffects();
  };
}
$('open-settings').onclick = () => $('settings').showModal();

// ---- Ripples: the same rings as in the phone app, spreading from the cover ----

let phase = 0.3;
let last = 0;
let frame = 0;
function drawRipples() {
  const canvas = $('ripples');
  const scale = Math.min(devicePixelRatio, 1); // the rings are soft anyway, and this takes much less memory
  const width = innerWidth;
  const height = innerHeight;
  if (canvas.width !== Math.round(width * scale) || canvas.height !== Math.round(height * scale)) {
    canvas.width = Math.round(width * scale);
    canvas.height = Math.round(height * scale);
  }
  const g = canvas.getContext('2d');
  g.setTransform(scale, 0, 0, scale, 0, 0);
  g.clearRect(0, 0, width, height);
  const box = $('cover').getBoundingClientRect();
  const x = box.x + box.width / 2;
  const y = box.y + box.height / 2;
  const reach = Math.hypot(width, height) * 0.8;
  const color = themes[theme ?? 'ink'][4];
  const glow = g.createRadialGradient(x, y, 0, x, y, reach);
  glow.addColorStop(0, `${color}3d`);
  glow.addColorStop(1, `${color}00`);
  g.fillStyle = glow;
  g.fillRect(0, 0, width, height);
  for (let ring = 0; ring < 7; ring++) {
    const grown = (phase + ring / 7) % 1;
    g.beginPath();
    g.arc(x, y, reach * grown, 0, Math.PI * 2);
    g.lineWidth = 2 + 16 * grown;
    g.globalAlpha = (1 - grown) * 0.26;
    g.strokeStyle = color;
    g.stroke();
  }
  g.globalAlpha = 1;
}
function ripple() {
  cancelAnimationFrame(frame);
  last = performance.now();
  const step = (now) => {
    frame = requestAnimationFrame(step);
    if (now - last < 30) return; // 30 frames a second is plenty for slow rings, at half the work
    phase = (phase + Math.min(now - last, 100) / 14000) % 1;
    last = now;
    drawRipples();
  };
  drawRipples();
  if (!audio.paused && effects.ripples) frame = requestAnimationFrame(step);
}

// ---- Liquid glass: bends what is behind the edges of each .glass box ----
// The map says, for every pixel, which way to look: red is sideways, green is up and down.

function lens(box, id) {
  const { offsetWidth: width, offsetHeight: height } = box;
  if (!width || !height) return;
  const w = Math.ceil(width / 2);
  const h = Math.ceil(height / 2);
  const radius = Math.min(parseFloat(getComputedStyle(box).borderRadius) / 2, w / 2, h / 2);
  const edge = Math.min(16, w / 2, h / 2);
  const canvas = el('canvas', { width: w, height: h });
  const g = canvas.getContext('2d');
  const map = g.createImageData(w, h);
  for (let y = 0, i = 0; y < h; y++) {
    for (let x = 0; x < w; x++, i += 4) {
      const cx = x + 0.5 - w / 2;
      const cy = y + 0.5 - h / 2;
      const qx = Math.abs(cx) - w / 2 + radius;
      const qy = Math.abs(cy) - h / 2 + radius;
      const corner = Math.hypot(Math.max(qx, 0), Math.max(qy, 0));
      const inside = radius - corner - Math.min(Math.max(qx, qy), 0); // distance to the edge
      const bend = Math.max(0, 1 - Math.max(inside, 0) / edge) ** 2;
      let nx = qx > qy ? 1 : 0;
      let ny = 1 - nx;
      if (qx > 0 && qy > 0) [nx, ny] = [qx / corner, qy / corner];
      map.data[i] = 128 - Math.sign(cx) * nx * bend * 127;
      map.data[i + 1] = 128 - Math.sign(cy) * ny * bend * 127;
      map.data[i + 2] = 128;
      map.data[i + 3] = 255;
    }
  }
  g.putImageData(map, 0, 0);
  const make = (tag, attributes, ...children) => {
    const node = document.createElementNS('http://www.w3.org/2000/svg', tag);
    for (const [key, value] of Object.entries(attributes)) node.setAttribute(key, value);
    node.append(...children);
    return node;
  };
  document.getElementById(id)?.remove();
  $('lenses').append(make('filter', { id, x: 0, y: 0, width, height, filterUnits: 'userSpaceOnUse', 'color-interpolation-filters': 'sRGB' },
    make('feImage', { href: canvas.toDataURL(), x: 0, y: 0, width, height, preserveAspectRatio: 'none', result: 'map' }),
    make('feGaussianBlur', { in: 'SourceGraphic', stdDeviation: 2, result: 'soft' }),
    make('feDisplacementMap', { in: 'soft', in2: 'map', scale: 70, xChannelSelector: 'R', yChannelSelector: 'G' })));
  box.style.backdropFilter = `url(#${id})`;
}

// Only Chromium browsers can bend a backdrop; the others keep the plain blur from style.css.
if (navigator.userAgentData) {
  const boxes = [...document.querySelectorAll('aside .glass, .tools .glass, .controls')];
  let timer;
  const watch = new ResizeObserver(() => {
    clearTimeout(timer);
    timer = setTimeout(() => boxes.forEach((box, i) => lens(box, `lens-${i}`)), 120);
  });
  boxes.forEach((box) => watch.observe(box));
}

new ResizeObserver(() => { drawOrder(); drawRipples(); }).observe(document.body);
$('cover').append(art(null));
drawOrder();
drawTime();
setVolume(volume);
useEffects();
const refresh = () => load().catch((error) => toast(error.message));
refresh();
const busy = () => adding || document.querySelector('dialog[open], :popover-open');
addEventListener('focus', () => { if (!busy()) refresh(); });

// Shows changes made on the phone, and whether it is connected.
setInterval(async () => {
  if (document.hidden) return;
  const state = await call('/state').catch(() => null);
  $('connection').textContent = state?.phone ? 'Phone connected' : 'Connect your phone';
  if (state && state.version !== version && !busy()) refresh();
}, 3000);
