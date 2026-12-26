// Local pilot server. One process, SQLite and files on disk, no dependencies.
import { createServer } from 'node:http';
import { DatabaseSync } from 'node:sqlite';
import { createHash, randomBytes, randomInt, randomUUID } from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const WEB_DIR = path.join(here, '..', 'web');
const PROMPTS = path.join(here, '..', 'android/app/src/main/assets/prompts/en/prompts.tsv');

const MAX_AUDIO = 10 * 1024 * 1024;
const MAX_PHOTO = 8 * 1024 * 1024;
const MAX_PHOTOS = 200;
const MAX_JSON = 2 * 1024 * 1024;
const PAIRING_MINUTES = 15;
const LINK_HOURS = 24;
const SESSION_DAYS = 90;
const CODE_ALPHABET = 'ABCDEFGHJKMNPQRSTUVWXYZ23456789'; // no look-alikes
const NOTE_TYPES = new Set(['audio/webm', 'audio/mp4', 'audio/aac', 'audio/ogg', 'audio/mpeg']);
const STATIC = {
  '/': ['index.html', 'text/html; charset=utf-8'],
  '/app.js': ['app.js', 'text/javascript; charset=utf-8'],
  '/style.css': ['style.css', 'text/css; charset=utf-8'],
};

const hash = (value) => createHash('sha256').update(value).digest('hex');
const isId = (value) => typeof value === 'string' && /^[A-Za-z0-9-]{8,64}$/.test(value);
const isTime = (value) => typeof value === 'string' && /^([01]\d|2[0-3]):[0-5]\d$/.test(value);

class HttpError extends Error {
  constructor(status, message) { super(message); this.status = status; }
}

export function createApp({ dataDir, now = () => new Date() }) {
  const dirs = {
    recordings: path.join(dataDir, 'recordings'),
    notes: path.join(dataDir, 'voice-notes'),
    photos: path.join(dataDir, 'photos'),
  };
  for (const dir of Object.values(dirs)) fs.mkdirSync(dir, { recursive: true });
  const db = new DatabaseSync(path.join(dataDir, 'parentcare.db'));
  db.exec('pragma journal_mode = wal; pragma foreign_keys = on;');
  db.exec(fs.readFileSync(path.join(here, 'schema.sql'), 'utf8'));
  // Databases made before the consent ordering rule need the new column.
  if (!db.prepare('pragma table_info(recordings)').all().some((c) => c.name === 'mime')) {
    db.exec("alter table recordings add column mime text not null default 'audio/aac'");
  }
  if (!db.prepare('pragma table_info(recordings)').all().some((c) => c.name === 'event_seq')) {
    db.exec('alter table recordings add column event_seq integer not null default 0');
    // Rows from before this rule are treated as arriving now, so an upgrade
    // never deletes an answer that was already there.
    db.exec(`update recordings set event_seq =
      (select coalesce(max(seq), 0) from events e where e.home_id = recordings.home_id)`);
  }

  const statements = new Map();
  const sql = (text) => {
    if (!statements.has(text)) statements.set(text, db.prepare(text));
    return statements.get(text);
  };
  const iso = () => now().toISOString();
  const transaction = (work) => {
    db.exec('begin immediate');
    try { const result = work(); db.exec('commit'); return result; }
    catch (error) { db.exec('rollback'); throw error; }
  };
  const prompts = loadPrompts();
  const failures = new Map(); // client address -> recent wrong codes

  // ---- homes, codes and sessions ------------------------------------------

  function createHome(name) {
    const id = randomUUID();
    transaction(() => {
      sql('insert into homes (id, name, created_at) values (?, ?, ?)').run(id, name, iso());
      sql('insert into reminders (id, home_id, name, time) values (?, ?, ?, ?)')
        .run('medicine_morning', id, 'Morning medicine', '09:00');
    });
    return id;
  }

  function issueCode(homeId, kind) {
    const code = kind === 'device'
      ? Array.from({ length: 8 }, () => CODE_ALPHABET[randomInt(CODE_ALPHABET.length)]).join('')
      : randomBytes(24).toString('base64url');
    const minutes = kind === 'device' ? PAIRING_MINUTES : LINK_HOURS * 60;
    const expiresAt = new Date(now().getTime() + minutes * 60_000).toISOString();
    sql('insert into one_time_codes (code_hash, home_id, kind, expires_at) values (?, ?, ?, ?)')
      .run(hash(code), homeId, kind, expiresAt);
    return { code, expiresAt };
  }

  function redeemCode(raw, kind, address) {
    const minuteAgo = now().getTime() - 60_000;
    const recent = (failures.get(address) ?? []).filter((at) => at > minuteAgo);
    if (recent.length >= 10) throw new HttpError(429, 'Too many wrong codes. Wait a minute.');
    const code = kind === 'device' ? String(raw ?? '').toUpperCase().replace(/[^A-Z0-9]/g, '') : String(raw ?? '');
    const claimed = sql(`update one_time_codes set used_at = ?
      where code_hash = ? and kind = ? and used_at is null and expires_at > ? returning home_id`)
      .get(iso(), hash(code), kind, iso());
    if (!claimed) {
      failures.set(address, [...recent, now().getTime()]);
      throw new HttpError(401, 'This code is wrong, used or expired.');
    }
    const token = randomBytes(32).toString('base64url');
    sql('insert into sessions (token_hash, home_id, kind, created_at) values (?, ?, ?, ?)')
      .run(hash(token), claimed.home_id, kind, iso());
    return { token, homeId: claimed.home_id };
  }

  function sessionHome(token, kind) {
    if (!token) throw new HttpError(401, 'Sign in first.');
    const row = sql('select home_id, created_at from sessions where token_hash = ? and kind = ?').get(hash(token), kind);
    if (!row) throw new HttpError(401, 'Sign in first.');
    if (kind === 'family' && now() - new Date(row.created_at) > SESSION_DAYS * 86_400_000) {
      throw new HttpError(401, 'This sign-in has expired.');
    }
    return row.home_id;
  }

  // ---- rules ----------------------------------------------------------------

  /** The tablet's log order decides, not timestamps: its clock can be wrong. */
  function consentOf(homeId) {
    const row = sql(`select type from events where home_id = ? and type in ('CONSENT_ACCEPTED', 'CONSENT_WITHDRAWN')
      order by seq desc limit 1`).get(homeId);
    return { CONSENT_ACCEPTED: 'accepted', CONSENT_WITHDRAWN: 'withdrawn' }[row?.type] ?? 'not_accepted';
  }

  const recordingFile = (id) => path.join(dirs.recordings, `${id}.aac`);
  const noteFile = (id) => path.join(dirs.notes, `${id}.audio`);
  const photoFile = (id) => path.join(dirs.photos, `${id}.jpg`);

  /** File first: a row may only say "deleted" once the audio is gone. */
  function deleteRecording(homeId, id) {
    const row = sql('select id from recordings where id = ? and home_id = ?').get(id, homeId);
    if (!row) return false;
    fs.rmSync(recordingFile(id), { force: true });
    sql('update recordings set deleted_at = coalesce(deleted_at, ?) where id = ?').run(iso(), id);
    return true;
  }

  function purge(homeId) {
    for (const row of sql('select id from recordings where home_id = ? and deleted_at is null').all(homeId)) {
      deleteRecording(homeId, row.id);
    }
  }

  /**
   * A withdrawal only deletes audio that existed before it. Checking the event
   * number, rather than the current consent, is what makes a batch holding both
   * WITHDRAWN and ACCEPTED safe: the old answer is still deleted, and an answer
   * uploaded after the new acceptance (a higher number) survives.
   */
  function enforceWithdrawal(homeId) {
    const withdrawn = sql("select coalesce(max(seq), 0) as s from events where home_id = ? and type = 'CONSENT_WITHDRAWN'").get(homeId).s;
    if (!withdrawn) return 0;
    let removed = 0;
    for (const row of sql('select id from recordings where home_id = ? and deleted_at is null and event_seq < ?').all(homeId, withdrawn)) {
      if (deleteRecording(homeId, row.id)) removed += 1;
    }
    return removed;
  }

  /** Files with no live row are leftovers from a crash between writing and
   *  storing; only our own names, only inside the data folder. */
  function cleanOrphans() {
    const tables = [
      ['recordings', dirs.recordings, '.aac'],
      ['voice_notes', dirs.notes, '.audio'],
      ['photos', dirs.photos, '.jpg'],
    ];
    for (const [table, dir, extension] of tables) {
      const live = new Set(sql(`select id from ${table} where deleted_at is null`).all().map((row) => row.id));
      for (const name of fs.readdirSync(dir)) {
        // Only this folder, only these extensions. Anything without a live row
        // is a leftover from a crash between writing the file and storing it.
        const id = name.includes('.') ? name.slice(0, name.lastIndexOf('.')) : name;
        const temporary = name.endsWith('.tmp');
        if (!temporary && !name.endsWith(extension)) continue;
        if (temporary || !live.has(id)) fs.rmSync(path.join(dir, name), { force: true });
      }
    }
  }

  function saveEvents(homeId, events) {
    if (!Array.isArray(events) || events.length > 5000) throw new HttpError(400, 'Expected a list of events.');
    for (const event of events) {
      const valid = event && typeof event.id === 'string' && event.id.length <= 64 && event.id
        && /^[A-Z_]{1,40}$/.test(event.type) && !Number.isNaN(Date.parse(event.at))
        && event.fields && typeof event.fields === 'object' && !Array.isArray(event.fields);
      if (!valid) throw new HttpError(400, 'An event is not valid.');
    }
    const fresh = transaction(() => events.filter((event) => sql(`insert into events (home_id, id, at, type, fields)
      values (?, ?, ?, ?, ?) on conflict (home_id, id) do nothing`)
      .run(homeId, event.id, new Date(event.at).toISOString(), event.type, JSON.stringify(event.fields)).changes > 0));
    // Repeat the deletions even for events already stored: a crash may have
    // come between storing the event and removing the audio.
    for (const event of events) {
      if (event.type === 'RECORDING_DELETED') deleteRecording(homeId, String(event.fields.recordingId));
    }
    if (consentOf(homeId) === 'withdrawn') purge(homeId);
    // Repeat the ordering rule even for a batch already stored (crash safety).
    enforceWithdrawal(homeId);
    return fresh.length;
  }

  function reminderFacts(homeId) {
    const names = new Map(sql('select id, name from reminders where home_id = ?').all(homeId).map((r) => [r.id, r.name]));
    const facts = new Map();
    const rows = sql(`select at, type, fields from events where home_id = ? and type in
      ('REMINDER_SHOWN', 'REMINDER_DONE', 'REMINDER_MISSED_UNSHOWN', 'REMINDER_NO_RESPONSE') order by seq`).all(homeId);
    for (const row of rows) {
      const { reminderId, localDate } = JSON.parse(row.fields);
      if (!reminderId || !localDate) continue;
      const key = `${localDate} ${reminderId}`;
      const fact = facts.get(key) ?? { reminderId, name: names.get(reminderId) ?? 'Removed reminder', date: localDate, status: 'waiting', late: false };
      if (row.type === 'REMINDER_DONE' && fact.status !== 'done') {
        Object.assign(fact, { late: fact.status !== 'waiting', status: 'done', doneAt: row.at });
      } else if (fact.status === 'waiting' && row.type === 'REMINDER_NO_RESPONSE') fact.status = 'no_response';
      else if (fact.status === 'waiting' && row.type === 'REMINDER_MISSED_UNSHOWN') fact.status = 'tablet_off';
      facts.set(key, fact);
    }
    return [...facts.values()].sort((a, b) => b.date.localeCompare(a.date));
  }

  function settingsOf(homeId) {
    const home = sql('select question_time from homes where id = ?').get(homeId);
    const reminders = sql('select id, name, time from reminders where home_id = ? order by time, id').all(homeId);
    return { questionTime: home.question_time, reminderTime: reminders[0]?.time ?? '', reminders };
  }

  function saveSettings(homeId, body) {
    const { questionTime, reminders } = body ?? {};
    if (!isTime(questionTime)) throw new HttpError(400, 'The question time is not valid.');
    if (!Array.isArray(reminders) || reminders.length > 12) throw new HttpError(400, 'Use up to 12 reminders.');
    const known = new Set(sql('select id from reminders where home_id = ?').all(homeId).map((r) => r.id));
    const clean = reminders.map((r) => {
      const name = typeof r?.name === 'string' ? r.name.trim() : '';
      if (!name || name.length > 60) throw new HttpError(400, 'Each reminder needs a name of up to 60 letters.');
      if (!isTime(r.time)) throw new HttpError(400, `The time for "${name}" is not valid.`);
      return { id: known.has(r.id) ? r.id : `reminder-${randomUUID()}`, name, time: r.time };
    });
    if (new Set(clean.map((r) => r.id)).size !== clean.length) throw new HttpError(400, 'A reminder is listed twice.');
    transaction(() => {
      sql('update homes set question_time = ? where id = ?').run(questionTime, homeId);
      sql('delete from reminders where home_id = ?').run(homeId);
      for (const r of clean) sql('insert into reminders (id, home_id, name, time) values (?, ?, ?, ?)').run(r.id, homeId, r.name, r.time);
    });
    return settingsOf(homeId);
  }

  function overview(homeId) {
    const home = sql('select name, last_seen_at from homes where id = ?').get(homeId);
    const distinct = (type, key) => new Set(sql('select fields from events where home_id = ? and type = ?')
      .all(homeId, type).map((r) => JSON.parse(r.fields)[key]).filter(Boolean));
    const played = distinct('CLIP_PLAYED', 'clipId');
    const reminders = reminderFacts(homeId);
    return {
      name: home.name,
      lastSeenAt: home.last_seen_at,
      paired: Boolean(sql("select 1 from sessions where home_id = ? and kind = 'device' limit 1").get(homeId)),
      consent: consentOf(homeId),
      answers: sql(`select id, question_id, recorded_at, recovered from recordings
        where home_id = ? and deleted_at is null order by recorded_at desc limit 200`).all(homeId).map((r) => ({
        id: r.id, recordedAt: r.recorded_at, recovered: r.recovered === 1,
        question: prompts.get(String(r.question_id).split('#')[1]) ?? 'Daily question',
      })),
      notes: sql(`select id, recorded_at from voice_notes where home_id = ? and deleted_at is null
        order by recorded_at desc limit 200`).all(homeId).map((n) => ({ id: n.id, recordedAt: n.recorded_at, played: played.has(n.id) })),
      reminders: reminders.slice(0, 60),
      counts: {
        questionsPlayed: distinct('QUESTION_PLAYED', 'questionId').size,
        questionsAnswered: distinct('RECORDING_QUEUED', 'questionId').size,
        notesPlayed: played.size,
        remindersDone: reminders.filter((r) => r.status === 'done').length,
        remindersNoResponse: reminders.filter((r) => r.status === 'no_response').length,
        remindersTabletOff: reminders.filter((r) => r.status === 'tablet_off').length,
      },
      settings: settingsOf(homeId),
    };
  }

  // ---- routes ----------------------------------------------------------------

  const device = (req) => {
    const homeId = sessionHome(/^Bearer (.+)$/.exec(req.headers.authorization ?? '')?.[1], 'device');
    sql('update homes set last_seen_at = ? where id = ?').run(iso(), homeId);
    return homeId;
  };
  const family = (req) => sessionHome(/(?:^|;\s*)family=([^;]+)/.exec(req.headers.cookie ?? '')?.[1], 'family');

  const routes = [
    // Tablet
    ['POST', '/api/bootstrap', async (req, res) => {
      const body = await readJson(req);
      const { token, homeId } = redeemCode(body.pairingCode, 'device', req.socket.remoteAddress);
      json(res, 200, { deviceToken: token, ...settingsOf(homeId) });
    }],
    ['POST', '/api/events', async (req, res) => {
      const homeId = device(req);
      const body = await readJson(req);
      json(res, 200, { stored: saveEvents(homeId, body.events) });
    }],
    ['GET', '/api/settings', (req, res) => json(res, 200, settingsOf(device(req)))],
    ['POST', '/api/purge', (req, res) => { purge(device(req)); json(res, 200, { purged: true }); }],
    ['POST', '/api/recordings/:id', async (req, res, id) => {
      const homeId = device(req);
      const audio = await readBody(req, MAX_AUDIO);
      if (audio.length === 0) throw new HttpError(400, 'The recording is empty.');
      // Checked after the body arrives, so nothing can change in between.
      if (consentOf(homeId) !== 'accepted') throw new HttpError(403, 'The parent has not agreed to recording.');
      const existing = sql('select home_id, deleted_at from recordings where id = ?').get(id);
      if (existing) {
        if (existing.home_id !== homeId) throw new HttpError(409, 'This recording cannot be saved.');
        // Not a success: the tablet must never report a deleted recording as delivered.
        if (existing.deleted_at) throw new HttpError(410, 'This recording was deleted.');
        return json(res, 200, { stored: true, duplicate: true });
      }
      const at = Date.parse(req.headers['x-recorded-at'] ?? '');
      const arrivedAfter = sql('select coalesce(max(seq), 0) as s from events where home_id = ?').get(homeId).s;
      saveFile(recordingFile(id), audio);
      sql(`insert into recordings (id, home_id, question_id, recorded_at, received_at, recovered, bytes, event_seq)
        values (?, ?, ?, ?, ?, ?, ?, ?)`).run(id, homeId, String(req.headers['x-question-id'] ?? '').slice(0, 100),
        Number.isNaN(at) ? iso() : new Date(at).toISOString(), iso(), req.headers['x-recovered'] === 'true' ? 1 : 0, audio.length,
        arrivedAfter);
      json(res, 201, { stored: true });
    }],
    ['GET', '/api/voice-notes', (req, res) => {
      const homeId = device(req);
      const notes = sql('select id, recorded_at from voice_notes where home_id = ? and deleted_at is null order by recorded_at').all(homeId);
      json(res, 200, { notes: notes.map((n) => ({ id: n.id, recordedAt: n.recorded_at })) });
    }],
    ['GET', '/api/voice-notes/:id/audio', (req, res, id) => sendNote(req, res, device(req), id)],

    // Family
    ['POST', '/api/family/login', async (req, res) => {
      const { token } = redeemCode((await readJson(req)).code, 'family', req.socket.remoteAddress);
      res.setHeader('Set-Cookie', `family=${token}; HttpOnly; SameSite=Strict; Path=/; Max-Age=${SESSION_DAYS * 86_400}`);
      json(res, 200, { ok: true });
    }],
    ['POST', '/api/family/logout', (req, res) => {
      family(req);
      sql('delete from sessions where token_hash = ?').run(hash(/family=([^;]+)/.exec(req.headers.cookie)[1]));
      res.setHeader('Set-Cookie', 'family=; HttpOnly; SameSite=Strict; Path=/; Max-Age=0');
      json(res, 200, { ok: true });
    }],
    ['GET', '/api/family/overview', (req, res) => json(res, 200, overview(family(req)))],
    ['PUT', '/api/family/settings', async (req, res) => {
      const homeId = family(req);
      json(res, 200, saveSettings(homeId, await readJson(req)));
    }],
    ['POST', '/api/family/pairing-code', (req, res) => json(res, 200, issueCode(family(req), 'device'))],
    ['POST', '/api/family/invite', (req, res) => json(res, 200, issueCode(family(req), 'family'))],
    ['GET', '/api/family/recordings/:id/audio', (req, res, id) => {
      const row = sql('select mime from recordings where id = ? and home_id = ? and deleted_at is null').get(id, family(req));
      if (!row) throw new HttpError(404, 'Not found.');
      sendAudio(req, res, recordingFile(id), row.mime || 'audio/aac');
    }],
    ['DELETE', '/api/family/recordings/:id', (req, res, id) => {
      if (!deleteRecording(family(req), id)) throw new HttpError(404, 'Not found.');
      json(res, 200, { deleted: true });
    }],
    ['POST', '/api/family/voice-notes', async (req, res) => {
      const homeId = family(req);
      const mime = String(req.headers['content-type'] ?? '').split(';')[0].trim().toLowerCase();
      if (!NOTE_TYPES.has(mime)) throw new HttpError(415, 'This kind of audio is not supported.');
      const audio = await readBody(req, MAX_AUDIO);
      if (audio.length === 0) throw new HttpError(400, 'The voice note is empty.');
      const id = randomUUID();
      saveFile(noteFile(id), audio);
      sql('insert into voice_notes (id, home_id, recorded_at, mime, bytes) values (?, ?, ?, ?, ?)').run(id, homeId, iso(), mime, audio.length);
      json(res, 201, { id });
    }],
    ['GET', '/api/family/voice-notes/:id/audio', (req, res, id) => sendNote(req, res, family(req), id)],
    ['DELETE', '/api/family/voice-notes/:id', (req, res, id) => {
      const row = sql('select id from voice_notes where id = ? and home_id = ?').get(id, family(req));
      if (!row) throw new HttpError(404, 'Not found.');
      fs.rmSync(noteFile(id), { force: true });
      sql('update voice_notes set deleted_at = coalesce(deleted_at, ?) where id = ?').run(iso(), id);
      json(res, 200, { deleted: true });
    }],
    ['GET', '/api/photos', (req, res) => {
      const homeId = device(req);
      const photos = sql('select id, created_at from photos where home_id = ? and deleted_at is null order by created_at').all(homeId);
      json(res, 200, { photos: photos.map((p) => ({ id: p.id, createdAt: p.created_at })) });
    }],
    ['GET', '/api/photos/:id/image', (req, res, id) => {
      const row = sql('select id from photos where id = ? and home_id = ? and deleted_at is null').get(id, device(req));
      if (!row) throw new HttpError(404, 'Not found.');
      sendAudio(req, res, photoFile(id), 'image/jpeg');
    }],
    ['POST', '/api/family/photos', async (req, res) => {
      // Read the body before checking the session: refusing an upload that is
      // still arriving resets the connection instead of returning 401.
      const bytes = await readBody(req, MAX_PHOTO);
      const homeId = family(req);
      const mime = String(req.headers['content-type'] ?? '').split(';')[0].trim().toLowerCase();
      if (mime !== 'image/jpeg') throw new HttpError(415, 'Only JPEG photos are accepted.');
      // Check the bytes, not only the header: the first three are the JPEG marker.
      if (bytes.length < 3 || bytes[0] !== 0xff || bytes[1] !== 0xd8 || bytes[2] !== 0xff) {
        throw new HttpError(400, 'That file is not a JPEG photo.');
      }
      const active = sql('select count(*) as c from photos where home_id = ? and deleted_at is null').get(homeId).c;
      if (active >= MAX_PHOTOS) throw new HttpError(400, `This home already has ${MAX_PHOTOS} photos. Delete some first.`);
      const id = randomUUID();
      saveFile(photoFile(id), bytes);
      sql('insert into photos (id, home_id, created_at, bytes) values (?, ?, ?, ?)').run(id, homeId, iso(), bytes.length);
      json(res, 201, { id, createdAt: iso() });
    }],
    ['GET', '/api/family/photos', (req, res) => {
      const homeId = family(req);
      const photos = sql('select id, created_at from photos where home_id = ? and deleted_at is null order by created_at').all(homeId);
      json(res, 200, { photos: photos.map((p) => ({ id: p.id, createdAt: p.created_at })) });
    }],
    ['GET', '/api/family/photos/:id/image', (req, res, id) => {
      const row = sql('select id from photos where id = ? and home_id = ? and deleted_at is null').get(id, family(req));
      if (!row) throw new HttpError(404, 'Not found.');
      sendAudio(req, res, photoFile(id), 'image/jpeg');
    }],
    ['DELETE', '/api/family/photos/:id', (req, res, id) => {
      const row = sql('select id from photos where id = ? and home_id = ? and deleted_at is null').get(id, family(req));
      if (!row) throw new HttpError(404, 'Not found.');
      fs.rmSync(photoFile(id), { force: true });
      sql('update photos set deleted_at = ? where id = ?').run(iso(), id);
      json(res, 200, { deleted: true });
    }],
  ].map(([method, pattern, handler]) => ({
    method, handler, regex: new RegExp(`^${pattern.replace(':id', '([^/]+)')}$`),
  }));

  function sendNote(req, res, homeId, id) {
    const row = sql('select mime from voice_notes where id = ? and home_id = ? and deleted_at is null').get(id, homeId);
    if (!row) throw new HttpError(404, 'Not found.');
    sendAudio(req, res, noteFile(id), row.mime);
  }

  async function handle(req, res) {
    res.setHeader('X-Content-Type-Options', 'nosniff');
    res.setHeader('Referrer-Policy', 'no-referrer');
    res.setHeader('Cache-Control', 'no-store');
    res.setHeader('Content-Security-Policy', "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; media-src 'self' blob:; img-src 'self' blob: data:; base-uri 'none'; form-action 'none'; frame-ancestors 'none'");
    // Stops another website from reaching this server through the browser.
    const host = req.headers.host ?? '';
    if (!/^(127\.0\.0\.1|localhost)(:\d+)?$/.test(host)) throw new HttpError(421, 'Unknown host.');
    if (req.headers.origin && req.headers.origin !== `http://${host}`) throw new HttpError(403, 'Wrong origin.');

    const { pathname } = new URL(req.url, 'http://localhost');
    if (req.method === 'GET' && Object.hasOwn(STATIC, pathname)) {
      const [file, type] = STATIC[pathname];
      res.setHeader('Content-Type', type);
      return res.end(fs.readFileSync(path.join(WEB_DIR, file)));
    }
    for (const route of routes) {
      const match = route.method === req.method && route.regex.exec(pathname);
      if (!match) continue;
      if (match[1] !== undefined && !isId(match[1])) throw new HttpError(404, 'Not found.');
      return route.handler(req, res, match[1]);
    }
    throw new HttpError(404, 'Not found.');
  }

  const server = createServer(async (req, res) => {
    try {
      await handle(req, res);
    } catch (error) {
      const status = error instanceof HttpError ? error.status : 500;
      if (status === 500) console.error(`${req.method} ${req.url.split('?')[0]} failed:`, error);
      if (res.headersSent) return res.destroy();
      // Drain whatever the client is still sending, so a refused upload gets
      // the real status instead of a reset connection.
      if (!req.complete) { req.resume(); res.setHeader('Connection', 'close'); }
      json(res, status, { error: status === 500 ? 'Something went wrong on the server.' : error.message });
    }
  });

  // Before the server listens: drop half-written and orphaned media, and apply
  // the withdrawal rule to anything stored before the last crash.
  cleanOrphans();
  for (const home of sql('select id from homes').all()) enforceWithdrawal(home.id);

  return {
    server, createHome, issueCode,
    homes: () => sql('select id, name from homes order by created_at').all(),
    close: () => new Promise((done) => { server.closeAllConnections(); server.close(() => { db.close(); done(); }); }),
  };
}

// ---- helpers -----------------------------------------------------------------

function json(res, status, body) {
  res.statusCode = status;
  res.setHeader('Content-Type', 'application/json; charset=utf-8');
  res.end(JSON.stringify(body));
}

async function readBody(req, limit) {
  const chunks = [];
  let size = 0;
  let over = false;
  for await (const chunk of req) {
    size += chunk.length;
    if (size > limit) { over = true; continue; } // drain, so the client gets the 413
    chunks.push(chunk);
  }
  if (over) throw new HttpError(413, 'This is too large.');
  return Buffer.concat(chunks);
}

async function readJson(req) {
  let value;
  try { value = JSON.parse((await readBody(req, MAX_JSON)).toString('utf8')); }
  catch (error) { if (error instanceof HttpError) throw error; throw new HttpError(400, 'Expected JSON.'); }
  if (!value || typeof value !== 'object') throw new HttpError(400, 'Expected JSON.');
  return value;
}

/** Written to disk in full before it gets its real name. */
function saveFile(target, data) {
  const temp = `${target}.${randomUUID()}.tmp`;
  const fd = fs.openSync(temp, 'wx');
  try { fs.writeFileSync(fd, data); fs.fsyncSync(fd); } finally { fs.closeSync(fd); }
  fs.renameSync(temp, target);
}

/** Safari only plays audio from servers that answer range requests. */
function sendAudio(req, res, file, mime) {
  const { size } = fs.statSync(file);
  res.setHeader('Content-Type', mime);
  res.setHeader('Accept-Ranges', 'bytes');
  const range = /^bytes=(\d*)-(\d*)$/.exec(req.headers.range ?? '');
  let start = 0;
  let end = size - 1;
  if (range && (range[1] || range[2])) {
    if (range[1]) { start = Number(range[1]); if (range[2]) end = Math.min(Number(range[2]), size - 1); }
    else start = Math.max(0, size - Number(range[2]));
    if (start > end) {
      res.setHeader('Content-Range', `bytes */${size}`);
      throw new HttpError(416, 'Range not available.');
    }
    res.statusCode = 206;
    res.setHeader('Content-Range', `bytes ${start}-${end}/${size}`);
  }
  res.setHeader('Content-Length', end - start + 1);
  fs.createReadStream(file, { start, end }).on('error', () => res.destroy()).pipe(res);
}

function loadPrompts() {
  if (!fs.existsSync(PROMPTS)) return new Map();
  return new Map(fs.readFileSync(PROMPTS, 'utf8').split(/\r?\n/)
    .filter((line) => line && !line.startsWith('#') && line.includes('\t'))
    .map((line) => [line.slice(0, line.indexOf('\t')), line.slice(line.indexOf('\t') + 1)]));
}
