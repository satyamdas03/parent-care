import assert from 'node:assert/strict';
import fs from 'node:fs';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';
import { afterEach, beforeEach, test } from 'node:test';
import { DatabaseSync } from 'node:sqlite';
import { createApp } from '../app.mjs';

let app, base, dataDir, clock;
beforeEach(async () => {
  dataDir = fs.mkdtempSync(path.join(os.tmpdir(), 'parentcare-'));
  clock = new Date('2026-12-26T04:00:00Z');
  await open();
});
afterEach(async () => { await app.close(); fs.rmSync(dataDir, { recursive: true, force: true }); });

async function open() {
  app = createApp({ dataDir, now: () => new Date(clock) });
  await new Promise((done) => app.server.listen(0, '127.0.0.1', done));
  base = `http://127.0.0.1:${app.server.address().port}`;
}
const call = (method, url, { token, cookie, body, raw, headers = {} } = {}) => fetch(base + url, {
  method,
  headers: { ...(token && { Authorization: `Bearer ${token}` }), ...(cookie && { Cookie: cookie }), ...headers },
  body: raw ?? (body && JSON.stringify(body)),
});
async function household(name = 'Home') {
  const homeId = app.createHome(name);
  const pair = await call('POST', '/api/bootstrap', { body: { pairingCode: app.issueCode(homeId, 'device').code } });
  const login = await call('POST', '/api/family/login', { body: { code: app.issueCode(homeId, 'family').code } });
  return { homeId, token: (await pair.json()).deviceToken, cookie: login.headers.get('set-cookie').split(';')[0] };
}
let n = 0;
const event = (type, fields = {}) => ({ id: `event-${++n}`, at: '2026-12-26T03:30:00Z', type, fields });
const send = (home, ...events) => call('POST', '/api/events', { token: home.token, body: { events } });
const upload = (home, id = 'recording-1', raw = 'voice') => call('POST', `/api/recordings/${id}`, {
  token: home.token, raw, headers: { 'X-Question-Id': '2026-12-26#p3', 'X-Recorded-At': '2026-12-26T04:00:00Z' },
});
const view = async (home) => (await call('GET', '/api/family/overview', { cookie: home.cookie })).json();
const audioFiles = () => fs.readdirSync(path.join(dataDir, 'recordings'));

test('the whole loop: answer up, voice note down, played mark back', async () => {
  const home = await household();
  await send(home, event('CONSENT_ACCEPTED'));
  assert.equal((await upload(home)).status, 201);
  const [answer] = (await view(home)).answers;
  assert.match(answer.question, /something you saw today/);
  assert.equal(await (await call('GET', `/api/family/recordings/${answer.id}/audio`, { cookie: home.cookie })).text(), 'voice');

  const { id } = await (await call('POST', '/api/family/voice-notes', { cookie: home.cookie, raw: 'reply', headers: { 'Content-Type': 'audio/webm;codecs=opus' } })).json();
  assert.deepEqual((await (await call('GET', '/api/voice-notes', { token: home.token })).json()).notes.map((x) => x.id), [id]);
  assert.equal(await (await call('GET', `/api/voice-notes/${id}/audio`, { token: home.token })).text(), 'reply');
  assert.equal((await view(home)).notes[0].played, false);
  await send(home, event('CLIP_PLAYED', { clipId: id }));
  assert.equal((await view(home)).notes[0].played, true);
});

test('family photos: upload, list, fetch, delete, and homes cannot cross', async () => {
  const [a, b] = [await household('A'), await household('B')];
  const jpeg = Buffer.from([0xff, 0xd8, 0xff, 0xe0, 1, 2, 3, 4]);
  const uploaded = await call('POST', '/api/family/photos', {
    cookie: a.cookie, raw: jpeg, headers: { 'Content-Type': 'image/jpeg' },
  });
  assert.equal(uploaded.status, 201);
  const { id } = await uploaded.json();

  assert.deepEqual((await (await call('GET', '/api/family/photos', { cookie: a.cookie })).json()).photos.map((p) => p.id), [id]);
  assert.deepEqual((await (await call('GET', '/api/photos', { token: a.token })).json()).photos.map((p) => p.id), [id]);
  assert.equal((await call('GET', `/api/family/photos/${id}/image`, { cookie: a.cookie })).status, 200);
  assert.equal((await call('GET', `/api/photos/${id}/image`, { token: a.token })).status, 200);

  assert.equal((await call('GET', `/api/family/photos/${id}/image`, { cookie: b.cookie })).status, 404);
  assert.equal((await call('GET', `/api/photos/${id}/image`, { token: b.token })).status, 404);
  assert.equal((await call('DELETE', `/api/family/photos/${id}`, { cookie: b.cookie })).status, 404);

  assert.equal((await call('DELETE', `/api/family/photos/${id}`, { cookie: a.cookie })).status, 200);
  assert.deepEqual((await (await call('GET', '/api/photos', { token: a.token })).json()).photos, []);
  assert.equal((await call('GET', `/api/photos/${id}/image`, { token: a.token })).status, 404);
});

test('only real JPEG bytes are accepted as a photo', async () => {
  const home = await household();
  assert.equal((await call('POST', '/api/family/photos', {
    cookie: home.cookie, raw: Buffer.from('not a jpeg'), headers: { 'Content-Type': 'image/jpeg' },
  })).status, 400);
  assert.equal((await call('POST', '/api/family/photos', {
    cookie: home.cookie, raw: Buffer.from([0xff, 0xd8, 0xff]), headers: { 'Content-Type': 'image/png' },
  })).status, 415);
});

test('a family cannot write into another home\'s photos', async () => {
  const [a, b] = [await household('A'), await household('B')];
  const jpeg = Buffer.from([0xff, 0xd8, 0xff, 0xdb]);
  const { id } = await (await call('POST', '/api/family/photos', {
    cookie: a.cookie, raw: jpeg, headers: { 'Content-Type': 'image/jpeg' },
  })).json();
  assert.deepEqual((await (await call('GET', '/api/family/photos', { cookie: b.cookie })).json()).photos, []);
  assert.equal((await call('DELETE', `/api/family/photos/${id}`, { cookie: b.cookie })).status, 404);
});

test('an old database keeps answers that came after its last withdrawal', async () => {
  await app.close();
  fs.rmSync(dataDir, { recursive: true, force: true });
  fs.mkdirSync(dataDir, { recursive: true });
  const old = new DatabaseSync(path.join(dataDir, 'parentcare.db'));
  old.exec(`
    create table homes (id text primary key, name text not null, question_time text not null default '10:00', created_at text not null, last_seen_at text);
    create table events (seq integer primary key autoincrement, home_id text not null, id text not null, at text not null, type text not null, fields text not null, unique (home_id, id));
    create table recordings (id text primary key, home_id text not null, question_id text, recorded_at text not null, received_at text not null, recovered integer not null default 0, bytes integer not null, deleted_at text);
  `);
  old.prepare("insert into homes (id, name, created_at) values ('old-home', 'Old', '2026-12-01T00:00:00Z')").run();
  const addEvent = old.prepare('insert into events (home_id, id, at, type, fields) values (?, ?, ?, ?, ?)');
  addEvent.run('old-home', 'e1', '2026-12-01T00:00:00Z', 'CONSENT_ACCEPTED', '{}');
  addEvent.run('old-home', 'e2', '2026-12-02T00:00:00Z', 'CONSENT_WITHDRAWN', '{}');
  addEvent.run('old-home', 'e3', '2026-12-03T00:00:00Z', 'CONSENT_ACCEPTED', '{}');
  old.prepare(`insert into recordings (id, home_id, question_id, recorded_at, received_at, bytes)
    values ('kept-answer', 'old-home', '2026-12-04#p1', '2026-12-04T00:00:00Z', '2026-12-04T00:00:00Z', 10)`).run();
  old.close();

  await open();
  const family = await call('POST', '/api/family/login', {
    body: { code: app.issueCode(app.homes()[0].id, 'family').code },
  });
  const overview = await (await call('GET', '/api/family/overview', {
    cookie: family.headers.get('set-cookie').split(';')[0],
  })).json();
  assert.deepEqual(overview.answers.map((a) => a.id), ['kept-answer']);
});

test('one family cannot reach another family', async () => {
  const [a, b] = [await household('A'), await household('B')];
  await send(a, event('CONSENT_ACCEPTED')); await send(b, event('CONSENT_ACCEPTED'));
  await upload(a);
  const { id } = await (await call('POST', '/api/family/voice-notes', { cookie: a.cookie, raw: 'x', headers: { 'Content-Type': 'audio/mp4' } })).json();
  for (const [method, url] of [['GET', '/api/family/recordings/recording-1/audio'], ['DELETE', '/api/family/recordings/recording-1'],
    ['GET', `/api/family/voice-notes/${id}/audio`], ['DELETE', `/api/family/voice-notes/${id}`]]) {
    assert.equal((await call(method, url, { cookie: b.cookie })).status, 404, `${method} ${url}`);
  }
  assert.equal((await call('GET', `/api/voice-notes/${id}/audio`, { token: b.token })).status, 404);
  assert.equal((await upload(b, 'recording-1', 'overwrite')).status, 409);
  await send(b, event('RECORDING_DELETED', { recordingId: 'recording-1' }));
  await call('POST', '/api/purge', { token: b.token });
  const [seenA, seenB] = [await view(a), await view(b)];
  assert.equal(seenA.answers.length, 1);
  assert.equal(seenB.answers.length + seenB.notes.length, 0);
});

test('every private route needs the right kind of sign-in', async () => {
  const home = await household();
  const device = [['POST', '/api/events'], ['GET', '/api/settings'], ['POST', '/api/purge'], ['POST', '/api/recordings/recording-1'], ['GET', '/api/voice-notes'], ['GET', '/api/voice-notes/note-1234/audio']];
  const family = [['GET', '/api/family/overview'], ['PUT', '/api/family/settings'], ['POST', '/api/family/pairing-code'], ['POST', '/api/family/invite'], ['POST', '/api/family/logout'],
    ['GET', '/api/family/recordings/recording-1/audio'], ['DELETE', '/api/family/recordings/recording-1'], ['POST', '/api/family/voice-notes'], ['GET', '/api/family/voice-notes/note-1234/audio'], ['DELETE', '/api/family/voice-notes/note-1234']];
  const familyToken = home.cookie.split('=')[1];
  for (const [method, url] of device) {
    assert.equal((await call(method, url)).status, 401, url);
    assert.equal((await call(method, url, { token: familyToken })).status, 401, `${url} with a family token`);
  }
  for (const [method, url] of family) {
    assert.equal((await call(method, url)).status, 401, url);
    assert.equal((await call(method, url, { cookie: `family=${home.token}` })).status, 401, `${url} with a device token`);
  }
});

test('codes work once, expire, and cannot be guessed quickly', async () => {
  const homeId = app.createHome('Home');
  const pair = (code) => call('POST', '/api/bootstrap', { body: { pairingCode: code } });
  const { code } = app.issueCode(homeId, 'device');
  assert.equal((await pair(`${code.slice(0, 4)} ${code.slice(4).toLowerCase()}`)).status, 200);
  assert.equal((await pair(code)).status, 401);
  const late = app.issueCode(homeId, 'device').code;
  clock = new Date(clock.getTime() + 16 * 60_000);
  assert.equal((await pair(late)).status, 401);
  assert.equal((await pair(app.issueCode(homeId, 'family').code)).status, 401);
  assert.equal((await pair('PILOT')).status, 401);
  let last; for (let i = 0; i < 10; i++) last = await pair('WRONG');
  assert.equal(last.status, 429);
});

test('nothing is stored without consent, and withdrawal deletes everything', async () => {
  const home = await household();
  assert.equal((await upload(home)).status, 403);
  await send(home, event('CONSENT_ACCEPTED'));
  await upload(home);
  assert.equal(audioFiles().length, 1);
  await send(home, event('CONSENT_WITHDRAWN'));
  assert.equal(audioFiles().length, 0);
  assert.equal((await view(home)).answers.length, 0);
  assert.equal((await upload(home, 'recording-2')).status, 403);
  await send(home, event('CONSENT_ACCEPTED'));
  assert.equal((await upload(home)).status, 410);
  assert.equal(audioFiles().length, 0);
});

test('a retried upload is stored once and keeps the first audio', async () => {
  const home = await household();
  await send(home, event('CONSENT_ACCEPTED'));
  await upload(home); assert.equal((await upload(home, 'recording-1', 'second')).status, 200);
  assert.equal((await view(home)).answers.length, 1);
  assert.equal(await (await call('GET', '/api/family/recordings/recording-1/audio', { cookie: home.cookie })).text(), 'voice');
});

test('reminder facts keep apart done, late, no response and frame off', async () => {
  const home = await household();
  const at = (localDate) => ({ reminderId: 'medicine_morning', localDate });
  const batch = [event('REMINDER_SHOWN', at('2026-12-26')), event('REMINDER_DONE', at('2026-12-26')), event('REMINDER_DONE', at('2026-12-26')),
    event('REMINDER_NO_RESPONSE', at('2026-12-25')), event('REMINDER_DONE', at('2026-12-25')),
    event('REMINDER_NO_RESPONSE', at('2026-12-24')), event('REMINDER_MISSED_UNSHOWN', at('2026-12-23')), event('REMINDER_SHOWN', at('2026-12-22'))];
  await send(home, ...batch); await send(home, ...batch);
  const { reminders, counts } = await view(home);
  assert.deepEqual(reminders.map((r) => [r.status, r.late]), [['done', false], ['done', true], ['no_response', false], ['tablet_off', false], ['waiting', false]]);
  assert.deepEqual([counts.remindersDone, counts.remindersNoResponse, counts.remindersTabletOff], [2, 1, 1]);
});

test('settings reach the tablet, bad ones change nothing', async () => {
  const home = await household();
  const save = (body) => call('PUT', '/api/family/settings', { cookie: home.cookie, body });
  const good = { questionTime: '11:15', reminders: [{ id: 'medicine_morning', name: 'BP tablet', time: '08:30' }, { name: 'Night tablet', time: '21:00' }] };
  assert.equal((await save(good)).status, 200);
  for (const bad of [{ ...good, questionTime: '25:00' }, { ...good, reminders: [{ name: '', time: '08:00' }] }, { ...good, reminders: [{ name: 'x', time: 'soon' }] }]) {
    assert.equal((await save(bad)).status, 400);
  }
  const got = await (await call('GET', '/api/settings', { token: home.token })).json();
  assert.equal(got.questionTime, '11:15');
  assert.deepEqual(got.reminders.map((r) => [r.name, r.time]), [['BP tablet', '08:30'], ['Night tablet', '21:00']]);
  assert.equal(got.reminders[0].id, 'medicine_morning');
});

test('data survives a restart', async () => {
  const home = await household();
  await send(home, event('CONSENT_ACCEPTED')); await upload(home);
  await app.close(); await open();
  assert.equal((await view(home)).answers.length, 1);
});

test('other websites and hosts are refused', async () => {
  const home = await household();
  assert.equal((await call('GET', '/api/family/overview', { cookie: home.cookie, headers: { Origin: 'http://evil.example' } })).status, 403);
  const status = await new Promise((done) => http.get(`${base}/`, { headers: { Host: 'evil.example' } }, (r) => { r.resume(); done(r.statusCode); }));
  assert.equal(status, 421);
});

test('oversized and malformed input is refused, and audio supports ranges', async () => {
  const home = await household();
  await send(home, event('CONSENT_ACCEPTED'));
  assert.equal((await upload(home, 'recording-1', Buffer.alloc(10 * 1024 * 1024 + 1))).status, 413);
  assert.equal((await upload(home, '..%2F..%2Fescape')).status, 404);
  assert.equal((await call('POST', '/api/events', { token: home.token, raw: 'not json' })).status, 400);
  assert.equal((await send(home, { id: 'x', type: 'MUTED' })).status, 400);
  await upload(home);
  const part = await call('GET', '/api/family/recordings/recording-1/audio', { cookie: home.cookie, headers: { Range: 'bytes=1-2' } });
  assert.deepEqual([part.status, part.headers.get('content-range'), await part.text()], [206, 'bytes 1-2/5', 'oi']);
});
