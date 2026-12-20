SELECT d.user_uid, d.installation_id FROM user_devices d
JOIN users u ON u.firebase_uid=d.user_uid AND u.state='active'
JOIN user_permissions p ON p.user_uid=d.user_uid
WHERE d.app='admin' AND d.installation_id>:after
AND (
  (:event='activation_request' AND p.permission='codes:view' AND EXISTS (
    SELECT 1 FROM access_requests WHERE id=:id AND status='pending' AND legacy_key IS NULL))
  OR (:event='dictionary_submission' AND p.permission='dictionary:view' AND EXISTS (
    SELECT 1 FROM dictionary_suggestions WHERE id=:id AND status='pending'))
)
ORDER BY d.installation_id LIMIT 100;
