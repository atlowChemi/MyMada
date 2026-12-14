CREATE TABLE access_sync_outbox (
  seq INTEGER PRIMARY KEY AUTOINCREMENT,
  request_id TEXT NOT NULL,
  owner_id TEXT NOT NULL,
  data TEXT NOT NULL
);

CREATE TRIGGER access_sync_insert AFTER INSERT ON access_requests
WHEN NEW.installation_uid IS NOT NULL BEGIN
  INSERT INTO access_sync_outbox(request_id,owner_id,data)
  VALUES(NEW.id,NEW.installation_uid,json_object(
    'id',NEW.id,'name',NEW.name,'email',NEW.email,'reason',NEW.reason,
    'status',NEW.status,'created_at',NEW.created_at,'reviewed_at',NEW.reviewed_at,
    'decision_reason',NEW.decision_reason,'expires_at',NEW.expires_at,'activated_at',NEW.activated_at));
END;

CREATE TRIGGER access_sync_update AFTER UPDATE ON access_requests
WHEN NEW.installation_uid IS NOT NULL BEGIN
  INSERT INTO access_sync_outbox(request_id,owner_id,data)
  VALUES(NEW.id,NEW.installation_uid,json_object(
    'id',NEW.id,'name',NEW.name,'email',NEW.email,'reason',NEW.reason,
    'status',NEW.status,'created_at',NEW.created_at,'reviewed_at',NEW.reviewed_at,
    'decision_reason',NEW.decision_reason,'expires_at',NEW.expires_at,'activated_at',NEW.activated_at));
END;

INSERT INTO access_sync_outbox(request_id,owner_id,data)
SELECT id,installation_uid,json_object(
  'id',id,'name',name,'email',email,'reason',reason,'status',status,
  'created_at',created_at,'reviewed_at',reviewed_at,'decision_reason',decision_reason,
  'expires_at',expires_at,'activated_at',activated_at)
FROM access_requests WHERE installation_uid IS NOT NULL;
