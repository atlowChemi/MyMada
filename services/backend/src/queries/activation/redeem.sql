UPDATE access_requests SET activated_at=:now
WHERE id=:id AND installation_uid=:uid AND status='approved' AND activated_at IS NULL
  AND expires_at>unixepoch('subsec')*1000 AND EXISTS (
    SELECT 1 FROM activation_credentials WHERE request_id=access_requests.id AND consumed_at IS NULL
      AND ((:kind='code' AND failed_attempts<5 AND code_verifier=:verifier)
        OR (:kind='link' AND link_verifier=:verifier))
  ) RETURNING id;
