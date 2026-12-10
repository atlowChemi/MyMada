-- Private credential handles for Syncular's 256-byte authentication context.
-- Expired entries are purged on the next successful authentication.
CREATE TABLE auth_sessions (
  id TEXT PRIMARY KEY NOT NULL,
  token TEXT NOT NULL,
  expires_at INTEGER NOT NULL
);
CREATE INDEX auth_sessions_expiry ON auth_sessions(expires_at);
