SELECT d.fcm_token FROM review_notifications n
JOIN user_devices d ON d.installation_id=n.installation_id AND d.user_uid=n.owner_uid AND d.app='admin'
JOIN users u ON u.firebase_uid=n.owner_uid AND u.state='active'
JOIN user_permissions p ON p.user_uid=n.owner_uid
WHERE n.id=:id AND n.lease_id=:lease AND (
  (n.event='admin_activation' AND p.permission='codes:view' AND EXISTS (
    SELECT 1 FROM access_requests WHERE id=n.source_id AND status='pending'))
  OR (n.event='admin_dictionary' AND p.permission='dictionary:view' AND EXISTS (
    SELECT 1 FROM dictionary_suggestions WHERE id=n.source_id AND status='pending'))
) LIMIT 1;
