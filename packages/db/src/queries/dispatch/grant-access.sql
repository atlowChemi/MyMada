INSERT INTO user_permissions(user_uid,permission) VALUES (:uid,'dispatch:read')
ON CONFLICT DO NOTHING;
