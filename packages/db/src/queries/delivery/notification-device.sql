SELECT d.user_uid,d.fcm_token,r.expires_at FROM user_devices d
JOIN access_requests r ON r.installation_uid=d.user_uid
WHERE d.installation_id=:installation AND d.app='mymada' AND r.id=:id AND r.activated_at IS NULL;
