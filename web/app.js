const $ = (id) => document.getElementById(id);
const MAX_NOTE_MS = 3 * 60_000;
let overview;
let photos = [];
let settingsDirty = false;
let statusTimer;

// ---- small helpers -------------------------------------------------------------

function el(tag, props = {}, ...children) {
  const node = Object.assign(document.createElement(tag), props);
  node.append(...children);
  return node;
}

function say(text, ms = 4000) {
  $('status').textContent = text;
  clearTimeout(statusTimer);
  statusTimer = setTimeout(() => { $('status').textContent = ''; }, ms);
}

async function api(method, path, body, type) {
  let response;
  try {
    response = await fetch(path, {
      method,
      headers: body ? { 'Content-Type': type ?? 'application/json' } : {},
      body: body && !type ? JSON.stringify(body) : body,
    });
  } catch {
    throw new Error('The server cannot be reached. Check that it is running.');
  }
  const data = await response.json().catch(() => ({}));
  if (!response.ok) throw Object.assign(new Error(data.error ?? 'Something went wrong.'), { status: response.status });
  return data;
}

function run(button, work) {
  return async (event) => {
    event?.preventDefault();
    button.disabled = true;
    try { await work(); } catch (error) { say(error.message, 9000); } finally { button.disabled = false; }
  };
}

const when = (iso) => new Date(iso).toLocaleString([], { weekday: 'short', day: 'numeric', month: 'short', hour: 'numeric', minute: '2-digit' });
const day = (date) => new Date(`${date}T12:00:00`).toLocaleDateString([], { weekday: 'short', day: 'numeric', month: 'short' });

// ---- playback --------------------------------------------------------------------

const audio = new Audio();
let playing;

function playButton(path, label, className = '') {
  const button = el('button', { type: 'button', className, textContent: label });
  button.dataset.path = path;
  button.dataset.label = label;
  if (playing === path) button.textContent = 'Stop';
  button.onclick = async () => {
    const same = playing === path;
    stopPlaying();
    if (same) return;
    playing = path;
    audio.src = path;
    markPlaying();
    try { await audio.play(); } catch (error) {
      if (error.name === 'AbortError') return;
      stopPlaying();
      say('This recording could not be played here. Try another browser.');
    }
  };
  return button;
}
function markPlaying() {
  for (const button of document.querySelectorAll('button[data-path]')) {
    button.textContent = button.dataset.path === playing ? 'Stop' : button.dataset.label;
  }
}
function stopPlaying() { audio.pause(); playing = undefined; markPlaying(); }
audio.onended = stopPlaying;

function deleteButton(path, question, done) {
  const button = el('button', { type: 'button', className: 'danger', textContent: 'Delete' });
  button.onclick = () => {
    if (confirm(question)) run(button, async () => { stopPlaying(); await api('DELETE', path); say(done); await load(); })();
  };
  return button;
}

function drawPhotos() {
  $('photos-list').replaceChildren(...(photos.length ? photos.map((photo) => el('li', {},
    el('img', { src: `/api/family/photos/${photo.id}/image`, alt: 'Family photo on the frame', loading: 'lazy' }),
    deleteButton(`/api/family/photos/${photo.id}`, 'Remove this photo from the frame?', 'Photo removed.'),
  )) : [el('li', { className: 'empty', textContent: 'No photos yet. The frame is showing its built-in pictures.' })]));
}

/** Shrinks in the browser, which also drops the location and camera data
 *  inside the original file. */
async function shrinkPhoto(file) {
  let bitmap;
  try {
    bitmap = await createImageBitmap(file);
  } catch {
    throw new Error(`${file.name} could not be opened by this browser. Try a JPEG or PNG.`);
  }
  const scale = Math.min(1, 1920 / Math.max(bitmap.width, bitmap.height));
  const canvas = document.createElement('canvas');
  canvas.width = Math.round(bitmap.width * scale);
  canvas.height = Math.round(bitmap.height * scale);
  canvas.getContext('2d').drawImage(bitmap, 0, 0, canvas.width, canvas.height);
  bitmap.close?.();
  return new Promise((resolve) => canvas.toBlob(resolve, 'image/jpeg', 0.85));
}

$('photo-input').onchange = async (event) => {
  const files = [...event.target.files];
  event.target.value = '';
  for (const file of files) {
    try {
      say(`Preparing ${file.name}…`);
      if (!file.type.startsWith('image/')) throw new Error(`${file.name} is not a picture.`);
      const blob = await shrinkPhoto(file);
      if (!blob) throw new Error(`${file.name} could not be prepared.`);
      await api('POST', '/api/family/photos', blob, 'image/jpeg');
    } catch (error) {
      say(error.message, 9000);
      return;
    }
  }
  say(files.length === 1 ? 'Photo added. The frame picks it up when it next checks in.' : `${files.length} photos added.`);
  await load();
};

// ---- drawing ---------------------------------------------------------------------

const EMPTY = {
  not_accepted: 'Waiting for your parent to agree to recording on the frame.',
  withdrawn: 'Your parent has turned recording off.',
  accepted: 'When your parent answers the first question, it will play here.',
};
const STATUS = { done: 'Done pressed', no_response: 'No response', tablet_off: 'Frame was off', waiting: 'Waiting' };

function rows(id, items, empty) {
  $(id).replaceChildren(...(items.length ? items : [el('li', { className: 'empty', textContent: empty })]));
}

function draw() {
  drawPhotos();
  $('demo-banner').hidden = !/made up/i.test(overview.name ?? '');
  const { answers, notes, reminders, counts, consent } = overview;
  const [latest, ...earlier] = answers;

  $('latest-question').textContent = latest ? latest.question : EMPTY[consent];
  $('latest-when').textContent = latest ? `Answered ${when(latest.recordedAt)}` : '';
  $('latest-player').replaceChildren(...(latest ? [
    playButton(`/api/family/recordings/${latest.id}/audio`, 'Play the answer', 'play'),
    ...(latest.recovered ? [el('p', { className: 'cut', textContent: 'The frame restarted during this recording, so it may be cut short.' })] : []),
  ] : []));

  rows('answers', earlier.map((a) => el('li', {},
    el('div', {}, a.question, el('small', { textContent: when(a.recordedAt) + (a.recovered ? '. May be cut short.' : '') })),
    playButton(`/api/family/recordings/${a.id}/audio`, 'Play'),
    deleteButton(`/api/family/recordings/${a.id}`, 'Delete this answer for everyone in the family?', 'Answer deleted.'),
  )), 'Older answers will collect here.');

  rows('notes', notes.slice(0, 5).map((n) => el('li', {},
    el('div', {}, n.played ? 'Played on the frame' : 'Not played yet', el('small', { textContent: `Sent ${when(n.recordedAt)}` })),
    playButton(`/api/family/voice-notes/${n.id}/audio`, 'Play'),
    deleteButton(`/api/family/voice-notes/${n.id}`, 'Delete this voice note?', 'Voice note deleted.'),
  )), 'You have not sent a voice note yet.');

  rows('reminders', reminders.slice(0, 14).map((r) => el('li', {},
    el('div', {}, r.name, el('small', { textContent: day(r.date) })),
    el('span', { className: `state ${r.status}`, textContent: STATUS[r.status] + (r.late ? ', late' : '') }),
  )), 'Nothing yet. The first reminder will show here.');

  const labels = {
    questionsPlayed: 'Questions played', questionsAnswered: 'Questions answered', notesPlayed: 'Voice notes played',
    remindersDone: 'Reminders marked done', remindersNoResponse: 'Reminders with no response', remindersTabletOff: 'Reminders missed because the frame was off',
  };
  $('counts').replaceChildren(...Object.entries(labels).flatMap(([key, label]) => [
    el('dt', { textContent: label }), el('dd', { textContent: counts[key] }),
  ]));

  $('frame-state').textContent = !overview.paired ? 'No frame is connected yet. Get a pairing code and enter it on the frame.'
    : overview.lastSeenAt ? `The frame last checked in ${when(overview.lastSeenAt)}.` : 'The frame is paired but has not checked in yet.';
  if (!settingsDirty) drawSettings(overview.settings);
}

function drawSettings(settings) {
  $('question-time').value = settings.questionTime;
  $('reminder-fields').replaceChildren(...settings.reminders.map(reminderField));
}
function reminderField(reminder) {
  const remove = el('button', { type: 'button', className: 'danger', textContent: 'Remove' });
  const field = el('fieldset', {},
    el('label', {}, 'Medicine name', el('input', { name: 'name', value: reminder.name, maxLength: 60, required: true })),
    el('label', {}, 'Time', el('input', { name: 'time', type: 'time', value: reminder.time, required: true })),
    remove);
  field.dataset.id = reminder.id ?? '';
  remove.onclick = () => { field.remove(); settingsDirty = true; };
  return field;
}

// ---- actions ---------------------------------------------------------------------

$('settings').oninput = () => { settingsDirty = true; };
$('add-reminder').onclick = () => {
  settingsDirty = true;
  const field = reminderField({ name: '', time: '09:00' });
  $('reminder-fields').append(field);
  field.querySelector('input').focus();
};
$('settings').onsubmit = run($('settings').querySelector('[type=submit]'), async () => {
  const reminders = [...$('reminder-fields').children].map((f) => ({
    id: f.dataset.id, name: f.querySelector('[name=name]').value, time: f.querySelector('[name=time]').value,
  }));
  const saved = await api('PUT', '/api/family/settings', { questionTime: $('question-time').value, reminders });
  settingsDirty = false;
  drawSettings(saved);
  say('Times saved. The frame picks them up when it next checks in.');
});

function showCode(text) { $('code').textContent = text; $('code').hidden = false; }
$('pair').onclick = run($('pair'), async () => {
  const { code } = await api('POST', '/api/family/pairing-code');
  showCode(`${code.slice(0, 4)} ${code.slice(4)}\nEnter this on the frame within 15 minutes. It works once.`);
});
$('invite').onclick = run($('invite'), async () => {
  const { code } = await api('POST', '/api/family/invite');
  showCode(`${location.origin}/#${code}\nSend this link privately. It works once, within 24 hours.`);
});
$('logout').onclick = run($('logout'), async () => { await api('POST', '/api/family/logout'); location.reload(); });

let recorder;
let note;
let previewUrl;
const recordButton = $('record');
const setRecording = (on) => {
  recordButton.textContent = on ? 'Stop recording' : 'Start recording';
  recordButton.classList.toggle('on', on);
};
recordButton.onclick = async () => {
  if (recorder?.state === 'recording') return recorder.stop();
  stopPlaying();
  recordButton.disabled = true;
  try {
    const stream = await navigator.mediaDevices.getUserMedia({ audio: true });
    const type = ['audio/mp4', 'audio/webm'].find((t) => MediaRecorder.isTypeSupported(t));
    const chunks = [];
    recorder = new MediaRecorder(stream, type ? { mimeType: type } : {});
    const timer = setTimeout(() => recorder.state === 'recording' && recorder.stop(), MAX_NOTE_MS);
    recorder.ondataavailable = (event) => chunks.push(event.data);
    recorder.onstop = () => {
      clearTimeout(timer);
      stream.getTracks().forEach((track) => track.stop());
      setRecording(false);
      note = new Blob(chunks, { type: recorder.mimeType.split(';')[0] });
      if (note.size === 0) return say('Nothing was recorded. Try again.');
      URL.revokeObjectURL(previewUrl);
      previewUrl = URL.createObjectURL(note);
      $('preview-audio').src = previewUrl;
      $('preview').hidden = false;
      recordButton.hidden = true;
    };
    recorder.start();
    setRecording(true);
  } catch (error) {
    say(error.name === 'NotAllowedError' ? 'Allow the microphone in your browser settings, then try again.' : 'No microphone could be used.');
  } finally { recordButton.disabled = false; }
};
function clearNote() {
  $('preview-audio').pause();
  $('preview').hidden = true;
  recordButton.hidden = false;
  note = undefined;
}
$('discard').onclick = clearNote;
$('send').onclick = run($('send'), async () => {
  await api('POST', '/api/family/voice-notes', note, note.type);
  clearNote();
  say('Voice note sent.');
  await load();
});

// ---- start -------------------------------------------------------------------------

async function load() {
  [overview, photos] = await Promise.all([
    api('GET', '/api/family/overview'),
    api('GET', '/api/family/photos').then((result) => result.photos),
  ]);
  $('signed-out').hidden = true;
  $('home').hidden = false;
  draw();
}
function signedOut(reason) {
  $('home').hidden = true;
  $('signed-out').hidden = false;
  if (reason) $('signed-out-reason').textContent = reason;
}
async function start() {
  const code = location.hash.slice(1);
  if (code) {
    history.replaceState(null, '', '/'); // keep the link out of the history
    try { await api('POST', '/api/family/login', { code }); } catch (error) {
      try { return await load(); } catch { return signedOut(`${error.message} Ask for a new link.`); }
    }
  }
  try { await load(); } catch (error) { signedOut(error.status === 401 ? '' : error.message); }
}
await start();
setInterval(() => {
  if (document.hidden || $('home').hidden) return;
  load().catch((error) => (error.status === 401 ? signedOut() : say(error.message)));
}, 15_000);
