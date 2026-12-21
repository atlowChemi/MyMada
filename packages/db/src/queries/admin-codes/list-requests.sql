WITH requests AS NOT MATERIALIZED (
  SELECT id, name, email, reason, status, created_at, reviewed_at, decision_reason, expires_at, activated_at,
    coalesce(created_at,0) AS sort_at,
    CASE WHEN activated_at IS NOT NULL THEN 'activated'
      WHEN status='approved' AND expires_at<=:at THEN 'expired' ELSE status END AS state
  FROM access_requests WHERE sort_at<=CASE WHEN :after::nullable(text) IS NULL THEN 9223372036854775807 ELSE :time END
    AND (:after::nullable(text) IS NULL OR (sort_at,id)<(:time,:after::nullable(text)))
    AND EXISTS (SELECT 1 FROM user_permissions JOIN users ON users.firebase_uid=user_uid AND users.state='active'
      WHERE user_uid=:uid AND permission='codes:view')
)
-- Separate ranges let SQLite use the chronological or status-leading index.
SELECT id, name, email, reason, status, created_at, reviewed_at, decision_reason, expires_at, activated_at, state FROM (
  SELECT * FROM requests WHERE :filter='all'
  UNION ALL
  SELECT * FROM requests WHERE status=CASE WHEN :filter IN ('expired','activated') THEN 'approved' ELSE :filter END
    AND state=:filter
  ORDER BY sort_at DESC,id DESC LIMIT 51
);
