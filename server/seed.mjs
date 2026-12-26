// Fills a fresh demo data folder with clearly made-up content, so the family
// page has something to show in two minutes. It never touches server/data.
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { DatabaseSync } from 'node:sqlite';

const here = path.dirname(fileURLToPath(import.meta.url));
const dir = process.argv[2];
if (!dir) {
  console.error('usage: node server/seed.mjs <data-dir>');
  process.exit(2);
}
fs.mkdirSync(path.join(dir, 'recordings'), { recursive: true });
fs.mkdirSync(path.join(dir, 'voice-notes'), { recursive: true });

const dbPath = path.join(dir, 'parentcare.db');
if (fs.existsSync(dbPath)) {
  const probe = new DatabaseSync(dbPath);
  const homes = probe.prepare('select count(*) as c from homes').get().c;
  probe.close();
  if (homes > 0) {
    console.log('Demo data already present; leaving it alone.');
    process.exit(0);
  }
}

const db = new DatabaseSync(dbPath);
db.exec(fs.readFileSync(path.join(here, 'schema.sql'), 'utf8'));

const home = 'demo-home-made-up';
const now = new Date();
const iso = now.toISOString();
const today = iso.slice(0, 10);

db.prepare('insert into homes (id, name, question_time, created_at) values (?, ?, ?, ?)')
  .run(home, 'Demo home (made up)', '10:00', iso);
const addReminder = db.prepare('insert into reminders (id, home_id, name, time) values (?, ?, ?, ?)');
addReminder.run('demo-morning', home, 'Morning medicine (made up)', '09:00');
addReminder.run('demo-night', home, 'Night medicine (made up)', '21:00');

let seq = 0;
const addEvent = db.prepare('insert into events (home_id, id, at, type, fields) values (?, ?, ?, ?, ?)');
function event(type, fields = {}, minutesAgo = 60) {
  seq += 1;
  const at = new Date(now.getTime() - minutesAgo * 60_000).toISOString();
  addEvent.run(home, `demo-event-${seq}`, at, type, JSON.stringify(fields));
}
event('STARTED', {}, 600);
event('CONSENT_ACCEPTED', {}, 600);
event('QUESTION_SHOWN', { questionId: `${today}#p2` }, 90);
event('QUESTION_PLAYED', { questionId: `${today}#p2` }, 90);
event('REMINDER_SHOWN', { reminderId: 'demo-morning', localDate: today }, 120);
event('REMINDER_DONE', { reminderId: 'demo-morning', localDate: today }, 118);

// A short gentle tone as the child's voice note. WAV keeps the demo playable
// without an audio encoder; the note row carries its own mime type.
function tone(frequency, seconds) {
  const rate = 8_000;
  const samples = Math.floor(rate * seconds);
  const pcm = Buffer.alloc(samples * 2);
  for (let i = 0; i < samples; i += 1) {
    const value = Math.round(Math.sin((2 * Math.PI * frequency * i) / rate) * 3_000);
    pcm.writeInt16LE(value, i * 2);
  }
  const wav = Buffer.alloc(44 + pcm.length);
  wav.write('RIFF', 0);
  wav.writeUInt32LE(36 + pcm.length, 4);
  wav.write('WAVEfmt ', 8);
  wav.writeUInt32LE(16, 16);
  wav.writeUInt16LE(1, 20);
  wav.writeUInt16LE(1, 22);
  wav.writeUInt32LE(rate, 24);
  wav.writeUInt32LE(rate * 2, 28);
  wav.writeUInt16LE(2, 32);
  wav.writeUInt16LE(16, 34);
  wav.write('data', 36);
  wav.writeUInt32LE(pcm.length, 40);
  pcm.copy(wav, 44);
  return wav;
}

const noteId = 'demo-note-made-up';
const wav = tone(440, 1.2);
fs.writeFileSync(path.join(dir, 'voice-notes', `${noteId}.audio`), wav);
db.prepare('insert into voice_notes (id, home_id, recorded_at, mime, bytes) values (?, ?, ?, ?, ?)')
  .run(noteId, home, new Date(now.getTime() - 30 * 60_000).toISOString(), 'audio/wav', wav.length);

// A made-up answer, so the demo opens on the feature the page exists for.
// It is a tone, not a voice, and the page says so above everything.
const answerId = 'demo-answer-made-up';
const answer = tone(523, 1.6);
fs.mkdirSync(path.join(dir, 'recordings'), { recursive: true });
fs.writeFileSync(path.join(dir, 'recordings', `${answerId}.aac`), answer);
db.prepare(`insert into recordings (id, home_id, question_id, recorded_at, received_at, bytes, mime)
  values (?, ?, ?, ?, ?, ?, ?)`).run(
  answerId, home, `${today}#p2`, new Date(now.getTime() - 45 * 60_000).toISOString(),
  new Date(now.getTime() - 44 * 60_000).toISOString(), answer.length, 'audio/wav',
);
event('RECORDING_QUEUED', {
  recordingId: answerId, fileName: `${answerId}.aac`, questionId: `${today}#p2`,
}, 44);

// The family page counts a note as played from this event.
event('CLIP_PLAYED', { clipId: noteId }, 25);

db.close();
console.log(`Demo data written to ${dir}. Everything in it is made up.`);
