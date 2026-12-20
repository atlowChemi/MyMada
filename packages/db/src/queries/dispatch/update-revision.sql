UPDATE users SET permissions_revision=:revision WHERE firebase_uid=:uid AND changes()=1;
