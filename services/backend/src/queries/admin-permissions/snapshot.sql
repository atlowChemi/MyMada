SELECT permissions_revision,
  (SELECT json_group_array(permission) FROM user_permissions WHERE user_uid=users.firebase_uid) AS grants
FROM users WHERE firebase_uid=:target;
