INSERT INTO vitals_revisions(revision,ranges,published_by,published_at)
SELECT revision+1,:ranges,:uid,:now FROM vitals_revisions
WHERE revision=:revision AND revision=(SELECT MAX(revision) FROM vitals_revisions)
  AND EXISTS (
    SELECT 1 FROM user_permissions JOIN users ON firebase_uid=user_uid AND state='active'
    WHERE user_uid=:uid AND permission='vitals:write'
  )
RETURNING revision;
