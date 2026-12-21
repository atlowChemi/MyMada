SELECT directory_permissions FROM users WHERE firebase_uid=:uid AND state='active' AND directory_permissions IS NOT NULL;
