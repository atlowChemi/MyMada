-- Explicitly grandfathered client-reported eligibility, not verified activation.
CREATE TABLE dispatch_legacy_access (
  installation_uid TEXT PRIMARY KEY NOT NULL REFERENCES users(firebase_uid),
  granted_at INTEGER NOT NULL CHECK (granted_at >= 0)
) STRICT;
