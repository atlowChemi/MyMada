CREATE TABLE alert_deliveries (
  id TEXT PRIMARY KEY NOT NULL CHECK(length(id)=36),
  kind TEXT NOT NULL CHECK(kind IN ('incident','report','outage')),
  event_id TEXT NOT NULL CHECK(length(event_id)=36),
  channel TEXT NOT NULL CHECK(channel IN ('email','fcm')),
  destination_key TEXT NOT NULL CHECK(length(destination_key)=64),
  user_uid TEXT NOT NULL CHECK(length(user_uid) BETWEEN 1 AND 128),
  installation_id TEXT,
  created_at INTEGER NOT NULL,
  due_at INTEGER,
  lease TEXT,
  attempts INTEGER NOT NULL DEFAULT 0,
  outcome TEXT CHECK(outcome IN ('accepted','ineligible','unavailable','ambiguous','temporary','permanent','configuration')),
  finished_at INTEGER,
  CHECK((channel='email' AND installation_id IS NULL) OR
        (channel='fcm' AND installation_id IS NOT NULL AND length(installation_id)=36)),
  CHECK((due_at IS NULL)=(finished_at IS NOT NULL)),
  CHECK(finished_at IS NULL OR (outcome IS NOT NULL AND lease IS NULL)),
  UNIQUE(kind,event_id,channel,destination_key)
) STRICT;
create index alert_delivery_due ON alert_deliveries(channel,due_at,id) WHERE due_at IS NOT NULL;
create index alert_delivery_expiry ON alert_deliveries(finished_at,id) WHERE finished_at IS NOT NULL;
