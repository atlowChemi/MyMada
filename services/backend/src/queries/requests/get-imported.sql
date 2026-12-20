SELECT id,name,email,reason,created_at,status,installation_uid,legacy_record,activated_at
FROM access_requests WHERE legacy_key=:key;
