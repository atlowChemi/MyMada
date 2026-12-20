SELECT d.fcm_token FROM user_devices d
JOIN users u ON u.firebase_uid=d.user_uid AND u.state='active'
JOIN user_permissions p ON p.user_uid=d.user_uid
WHERE d.installation_id=:installation AND d.user_uid=:uid AND d.app='admin' AND (
  (:event='admin_activation' AND p.permission='codes:view' AND EXISTS (
    SELECT 1 FROM access_requests WHERE id=:id AND status='pending' AND legacy_key IS NULL))
  OR (:event='admin_dictionary' AND p.permission='dictionary:view' AND EXISTS (
    SELECT 1 FROM dictionary_suggestions WHERE id=:id AND status='pending'))
) LIMIT 1;
