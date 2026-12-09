-- Mob Drop Tracker D1 Schema

CREATE TABLE IF NOT EXISTS events (
  event_id TEXT PRIMARY KEY,
  timestamp TEXT NOT NULL,
  event_type TEXT NOT NULL CHECK (event_type IN ('KILL', 'DROP', 'SEEN')),
  floor_number INTEGER NOT NULL DEFAULT 9999,
  floor_name TEXT NOT NULL DEFAULT 'Unknown Floor',
  mob_name TEXT NOT NULL,
  mob_id TEXT NOT NULL DEFAULT '',
  elite INTEGER NOT NULL DEFAULT 0 CHECK (elite IN (0, 1)),
  boss INTEGER NOT NULL DEFAULT 0 CHECK (boss IN (0, 1)),
  item_name TEXT NOT NULL DEFAULT '',
  item_id TEXT NOT NULL DEFAULT '',
  quantity INTEGER NOT NULL DEFAULT 0,
  source TEXT NOT NULL DEFAULT '',
  rarity TEXT NOT NULL DEFAULT '',
  stack_or_durability TEXT NOT NULL DEFAULT '',
  stats_text TEXT NOT NULL DEFAULT '',
  stats_hash TEXT NOT NULL DEFAULT '',
  mod_version TEXT NOT NULL DEFAULT '',
  created_at TEXT NOT NULL DEFAULT (datetime('now'))
);

CREATE INDEX IF NOT EXISTS idx_events_floor_mob
  ON events (floor_name, mob_name);

CREATE INDEX IF NOT EXISTS idx_events_type_ts
  ON events (event_type, timestamp);

CREATE TABLE IF NOT EXISTS mob_stats (
  floor_name TEXT NOT NULL,
  mob_name TEXT NOT NULL,
  floor_number INTEGER NOT NULL DEFAULT 9999,
  mob_id TEXT NOT NULL DEFAULT '',
  elite INTEGER NOT NULL DEFAULT 0,
  boss INTEGER NOT NULL DEFAULT 0,
  kills INTEGER NOT NULL DEFAULT 0,
  seen_count INTEGER NOT NULL DEFAULT 0,
  last_seen_at TEXT NOT NULL DEFAULT '',
  PRIMARY KEY (floor_name, mob_name)
);

CREATE TABLE IF NOT EXISTS drop_stats (
  floor_name TEXT NOT NULL,
  mob_name TEXT NOT NULL,
  item_name TEXT NOT NULL,
  stats_hash TEXT NOT NULL DEFAULT '',
  floor_number INTEGER NOT NULL DEFAULT 9999,
  mob_id TEXT NOT NULL DEFAULT '',
  elite INTEGER NOT NULL DEFAULT 0,
  item_id TEXT NOT NULL DEFAULT '',
  rarity TEXT NOT NULL DEFAULT '',
  stack_or_durability TEXT NOT NULL DEFAULT '',
  stats_text TEXT NOT NULL DEFAULT '',
  min_qty INTEGER NOT NULL DEFAULT 1,
  max_qty INTEGER NOT NULL DEFAULT 1,
  total_quantity INTEGER NOT NULL DEFAULT 0,
  drop_events INTEGER NOT NULL DEFAULT 0,
  PRIMARY KEY (floor_name, mob_name, item_name, stats_hash)
);

CREATE TABLE IF NOT EXISTS app_config (
  key TEXT PRIMARY KEY,
  value TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS active_viewers (
  viewer_id TEXT PRIMARY KEY,
  last_seen_epoch INTEGER NOT NULL
);

INSERT OR IGNORE INTO app_config (key, value) VALUES
  ('homepage', 'https://www.curseforge.com/minecraft/mc-addons/mob-drop-tracker'),
  ('fileUrl', 'https://www.curseforge.com/minecraft/mc-addons/mob-drop-tracker/files/10115693'),
  ('latestVersion', '1.7.13'),
  ('minVersion', '1.7.10'),
  ('mcVersion', '26.2'),
  ('changelog', 'Latest release on CurseForge');
