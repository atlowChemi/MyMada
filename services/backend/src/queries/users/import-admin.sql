INSERT INTO users(firebase_uid,name,email) VALUES (:uid,:name,:email)
ON CONFLICT(firebase_uid) DO NOTHING;
