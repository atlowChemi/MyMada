SELECT user_uid,fcm_token FROM user_devices
WHERE installation_id=:installation AND app='mymada' AND user_uid=(SELECT installation_uid FROM access_requests WHERE id=:id);
