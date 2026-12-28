SELECT u.firebase_uid,d.fcm_token FROM users u
JOIN user_permissions p ON p.user_uid=u.firebase_uid AND p.permission='alert:view'
LEFT JOIN user_devices d ON d.user_uid=u.firebase_uid AND d.app='admin'
  AND d.installation_id=:installation::nullable(text)
WHERE u.state='active' AND u.firebase_uid=:uid LIMIT 1;
