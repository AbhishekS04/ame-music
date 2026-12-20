CREATE TABLE IF NOT EXISTS profiles (
  user_id TEXT PRIMARY KEY,
  handle TEXT NOT NULL UNIQUE,
  display_name TEXT NOT NULL,
  display_name_lower TEXT NOT NULL,
  bio TEXT NOT NULL DEFAULT '',
  accent_color INTEGER NOT NULL DEFAULT -6559714,
  avatar_key TEXT,
  avatar_external_url TEXT,
  banner_key TEXT,
  is_public INTEGER NOT NULL DEFAULT 1,
  total_plays INTEGER NOT NULL DEFAULT 0,
  level INTEGER NOT NULL DEFAULT 1,
  active_days INTEGER NOT NULL DEFAULT 0,
  streak_days INTEGER NOT NULL DEFAULT 0,
  total_minutes INTEGER NOT NULL DEFAULT 0,
  week_activity_bits INTEGER NOT NULL DEFAULT 0,
  heatmap_compact TEXT NOT NULL DEFAULT '',
  top_artist TEXT,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_profiles_public_handle
  ON profiles (is_public, handle);

CREATE INDEX IF NOT EXISTS idx_profiles_public_name
  ON profiles (is_public, display_name_lower);

CREATE TABLE IF NOT EXISTS sessions (
  user_id TEXT PRIMARY KEY,
  token_hash TEXT NOT NULL,
  created_at INTEGER NOT NULL,
  FOREIGN KEY (user_id) REFERENCES profiles(user_id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_sessions_token_hash
  ON sessions (token_hash);

CREATE TABLE IF NOT EXISTS friend_requests (
  id TEXT PRIMARY KEY,
  from_user_id TEXT NOT NULL,
  to_user_id TEXT NOT NULL,
  status TEXT NOT NULL DEFAULT 'pending',
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  UNIQUE(from_user_id, to_user_id),
  FOREIGN KEY (from_user_id) REFERENCES profiles(user_id) ON DELETE CASCADE,
  FOREIGN KEY (to_user_id) REFERENCES profiles(user_id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_requests_to_status
  ON friend_requests (to_user_id, status, updated_at DESC);

CREATE INDEX IF NOT EXISTS idx_requests_from_status
  ON friend_requests (from_user_id, status, updated_at DESC);

CREATE TABLE IF NOT EXISTS friendships (
  user_id TEXT NOT NULL,
  friend_id TEXT NOT NULL,
  created_at INTEGER NOT NULL,
  PRIMARY KEY (user_id, friend_id),
  FOREIGN KEY (user_id) REFERENCES profiles(user_id) ON DELETE CASCADE,
  FOREIGN KEY (friend_id) REFERENCES profiles(user_id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_friendships_user_created
  ON friendships (user_id, created_at DESC);
