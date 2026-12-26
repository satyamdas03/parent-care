-- Plain SQL that ports to Postgres. Times are ISO-8601 UTC text.
create table if not exists homes (
  id text primary key,
  name text not null,
  question_time text not null default '10:00',
  created_at text not null,
  last_seen_at text
);
create table if not exists reminders (
  id text not null,
  home_id text not null references homes(id),
  name text not null,
  time text not null,
  primary key (home_id, id)
);
-- Only hashes of secrets are stored.
create table if not exists sessions (
  token_hash text primary key,
  home_id text not null references homes(id),
  kind text not null check (kind in ('device', 'family')),
  created_at text not null
);
create table if not exists one_time_codes (
  code_hash text primary key,
  home_id text not null references homes(id),
  kind text not null check (kind in ('device', 'family')),
  expires_at text not null,
  used_at text
);
create table if not exists events (
  seq integer primary key autoincrement,
  home_id text not null references homes(id),
  id text not null,
  at text not null,
  type text not null,
  fields text not null,
  unique (home_id, id)
);
-- A deleted recording keeps its row, so a late retry cannot bring it back.
create table if not exists recordings (
  id text primary key,
  home_id text not null references homes(id),
  question_id text,
  recorded_at text not null,
  received_at text not null,
  recovered integer not null default 0,
  bytes integer not null,
  mime text not null default 'audio/aac',
  -- The highest event number in the home when this audio arrived. A later
  -- withdrawal has a higher number, so this recording must then be deleted.
  event_seq integer not null default 0,
  deleted_at text
);
create table if not exists voice_notes (
  id text primary key,
  home_id text not null references homes(id),
  recorded_at text not null,
  mime text not null,
  bytes integer not null,
  deleted_at text
);
-- Family photos shown on the frame. JPEG only; the family page resizes first.
create table if not exists photos (
  id text primary key,
  home_id text not null references homes(id),
  created_at text not null,
  bytes integer not null,
  deleted_at text
);

