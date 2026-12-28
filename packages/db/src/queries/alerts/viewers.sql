SELECT p.user_uid FROM user_permissions p INDEXED BY alert_viewers
CROSS JOIN users u ON u.firebase_uid=p.user_uid
WHERE p.permission='alert:view' AND p.user_uid>:after AND u.state='active'
ORDER BY p.user_uid LIMIT 25;
