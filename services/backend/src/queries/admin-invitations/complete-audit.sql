UPDATE permission_audit SET permissions=(SELECT json_group_array(permission) FROM user_permissions WHERE user_uid=:uid)
WHERE revision=:revision;
