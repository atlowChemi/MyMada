INSERT INTO user_devices(user_uid,installation_id,fcm_token,updated_at)
VALUES (:uid,:id,:token,:now) ON CONFLICT(installation_id) DO UPDATE SET
  fcm_token=excluded.fcm_token, updated_at=excluded.updated_at
WHERE user_devices.user_uid=excluded.user_uid
RETURNING installation_id;
