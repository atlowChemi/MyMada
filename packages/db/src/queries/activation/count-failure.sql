UPDATE activation_credentials SET failed_attempts=failed_attempts+1
WHERE request_id=:id AND consumed_at IS NULL AND failed_attempts<5
  AND (CASE :kind WHEN 'code' THEN code_verifier WHEN 'link' THEN link_verifier END)<>:verifier
  AND EXISTS (SELECT 1 FROM access_requests WHERE id=request_id AND installation_uid=:uid
    AND status='approved' AND activated_at IS NULL AND expires_at>unixepoch('subsec')*1000);
