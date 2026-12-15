-- A bounded, PII-free invalidation signal and pagination generation.
CREATE TABLE admin_request_generation (
  id INTEGER PRIMARY KEY CHECK (id = 1),
  revision INTEGER NOT NULL
);

INSERT INTO admin_request_generation VALUES (1, 1);

CREATE TRIGGER admin_request_insert AFTER INSERT ON access_requests BEGIN
  UPDATE admin_request_generation SET revision=revision+1 WHERE id=1;
END;

CREATE TRIGGER admin_request_update AFTER UPDATE ON access_requests BEGIN
  UPDATE admin_request_generation SET revision=revision+1 WHERE id=1;
END;

CREATE TRIGGER admin_request_delete AFTER DELETE ON access_requests BEGIN
  UPDATE admin_request_generation SET revision=revision+1 WHERE id=1;
END;

CREATE INDEX access_requests_admin_history ON access_requests(COALESCE(created_at, 0) DESC, id DESC);
