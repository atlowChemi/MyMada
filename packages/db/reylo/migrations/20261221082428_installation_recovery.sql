CREATE TABLE installation_recovery (
  user_uid TEXT NOT NULL REFERENCES users(firebase_uid),
  installation_id TEXT NOT NULL,
  verifier TEXT NOT NULL UNIQUE,
  auth_time INTEGER NOT NULL,
  expires_at INTEGER NOT NULL,
  PRIMARY KEY (user_uid, installation_id)
) STRICT;
