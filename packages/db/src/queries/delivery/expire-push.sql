UPDATE activation_notifications SET completed_at=:now
WHERE request_id=:id AND installation_id=:installation AND completed_at IS NULL
  AND lease_id IS :lease::nullable(text) AND lease_until<=:now AND attempts<10
  AND EXISTS (
    SELECT 1 FROM access_requests r WHERE r.id=:id AND (r.activated_at IS NOT NULL OR r.expires_at<=:now)
      AND (:actionable=0 OR (r.activated_at IS NULL AND lease_until=0 AND outcome='retryable_failure'
        AND EXISTS (SELECT 1 FROM user_devices d WHERE d.installation_id=:installation
          AND d.app='mymada' AND d.user_uid=r.installation_uid)))
  );
