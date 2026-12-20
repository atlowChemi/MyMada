DELETE FROM user_devices WHERE user_uid=:uid AND installation_id=:installation AND fcm_token=:token
RETURNING installation_id;
