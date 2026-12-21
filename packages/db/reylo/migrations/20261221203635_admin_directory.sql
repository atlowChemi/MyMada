alter table users add column directory_permissions TEXT CHECK(directory_permissions IS NULL OR json_valid(directory_permissions));
UPDATE users SET directory_permissions=(
  SELECT json_group_array(permission ORDER BY permission) FROM user_permissions WHERE user_uid=users.firebase_uid
) WHERE firebase_uid IN (
  SELECT user_uid FROM user_permissions WHERE permission NOT IN ('chat:view','dispatch:read')
);
CREATE INDEX admin_directory ON users(id) WHERE directory_permissions IS NOT NULL OR state='pending';
CREATE TRIGGER directory_grant AFTER INSERT ON user_permissions
WHEN NEW.permission NOT IN ('chat:view','dispatch:read') OR EXISTS (
  SELECT 1 FROM users WHERE firebase_uid=NEW.user_uid AND directory_permissions IS NOT NULL
)
BEGIN
  UPDATE users SET directory_permissions=(
    SELECT json_group_array(permission ORDER BY permission) FROM user_permissions WHERE user_uid=NEW.user_uid
  ) WHERE firebase_uid=NEW.user_uid;
END;
CREATE TRIGGER directory_revoke AFTER DELETE ON user_permissions
BEGIN
  UPDATE users SET directory_permissions=(
    SELECT json_group_array(permission ORDER BY permission) FROM user_permissions WHERE user_uid=OLD.user_uid
    HAVING count(*) FILTER (WHERE permission NOT IN ('chat:view','dispatch:read'))>0
  ) WHERE firebase_uid=OLD.user_uid AND directory_permissions IS NOT NULL;
END;
