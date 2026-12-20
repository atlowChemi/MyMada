INSERT INTO access_requests(id,name,email,reason,status,created_at,legacy_key,legacy_record,imported_at)
VALUES (:id,:name,:email,:reason,'rejected',:createdAt,:key,:original,:now)
ON CONFLICT(legacy_key) DO UPDATE SET legacy_record=excluded.legacy_record
WHERE access_requests.id IS NOT excluded.id
  OR access_requests.name IS NOT excluded.name OR access_requests.email IS NOT excluded.email
  OR access_requests.reason IS NOT excluded.reason OR access_requests.created_at IS NOT excluded.created_at
  OR access_requests.legacy_record IS NOT excluded.legacy_record;
