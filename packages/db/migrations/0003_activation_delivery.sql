ALTER TABLE activation_emails ADD COLUMN queued_at INTEGER NOT NULL DEFAULT 0;

UPDATE activation_emails SET queued_at=created_at;

ALTER TABLE activation_emails ADD COLUMN resend_count INTEGER NOT NULL DEFAULT 0 CHECK (resend_count BETWEEN 0 AND 3);

ALTER TABLE activation_emails ADD COLUMN attempts INTEGER NOT NULL DEFAULT 0;

ALTER TABLE activation_emails ADD COLUMN first_attempt_at INTEGER;

ALTER TABLE activation_emails ADD COLUMN next_attempt_at INTEGER NOT NULL DEFAULT 0;

ALTER TABLE activation_emails ADD COLUMN lease_until INTEGER NOT NULL DEFAULT 0;

ALTER TABLE activation_emails ADD COLUMN lease_id TEXT;

ALTER TABLE activation_emails ADD COLUMN sent_at INTEGER;

ALTER TABLE activation_emails ADD COLUMN provider_id TEXT;

ALTER TABLE activation_emails ADD COLUMN last_error TEXT;

CREATE INDEX activation_email_due ON activation_emails(sent_at,next_attempt_at);

CREATE TABLE activation_resends (
  request_id TEXT NOT NULL REFERENCES access_requests(id),
  id TEXT NOT NULL,
  PRIMARY KEY (request_id,id)
) STRICT;

CREATE TABLE activation_notifications (
  request_id TEXT NOT NULL REFERENCES access_requests(id),
  installation_id TEXT NOT NULL,
  attempts INTEGER NOT NULL DEFAULT 0,
  next_attempt_at INTEGER NOT NULL DEFAULT 0,
  lease_until INTEGER NOT NULL DEFAULT 0,
  lease_id TEXT,
  completed_at INTEGER,
  last_error TEXT,
  PRIMARY KEY (request_id,installation_id)
) STRICT;
