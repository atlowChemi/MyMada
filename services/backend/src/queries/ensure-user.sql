INSERT INTO users(firebase_uid) VALUES (:uid) ON CONFLICT DO NOTHING;
