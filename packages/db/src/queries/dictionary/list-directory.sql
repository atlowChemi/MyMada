-- Drive the sparse edits tab from pending proposals, not the published catalog.
WITH entries AS (
  SELECT id,name COLLATE NOCASE AS name,definition,'term' AS source FROM dictionary_terms
  WHERE :filter='all' AND retired_operation_id IS NULL
  UNION ALL
  SELECT id,name COLLATE NOCASE AS name,definition,'term' FROM dictionary_terms
  WHERE :filter IN ('edits','pending') AND retired_operation_id IS NULL AND id IN (
    SELECT term_id FROM dictionary_suggestions INDEXED BY dictionary_one_pending
    WHERE status='pending' AND term_id IS NOT NULL
  )
  UNION ALL
  SELECT id,name COLLATE NOCASE AS name,definition,'creation' FROM dictionary_suggestions INDEXED BY dictionary_directory_creations
  WHERE :filter IN ('all','creations','pending') AND status='pending' AND term_id IS NULL
  UNION ALL
  SELECT id,name COLLATE NOCASE AS name,definition,'retired' FROM dictionary_terms
  WHERE :filter='retired' AND retired_operation_id IS NOT NULL
)
SELECT id,name,substr(definition,1,200) AS preview,source,
  CASE WHEN source='term' AND EXISTS (
    SELECT 1 FROM dictionary_suggestions WHERE term_id=entries.id AND status='pending'
  ) THEN 'edits' WHEN source='term' THEN 'published' ELSE source END AS state
FROM entries
-- Explicit name range lets SQLite seek into each branch of the merge.
WHERE name>=:name AND (name,id,source)>(:name,:id,:source)
  AND EXISTS (
    SELECT 1 FROM user_permissions JOIN users ON users.firebase_uid=user_uid AND users.state='active'
    WHERE user_uid=:uid AND permission='dictionary:view'
  )
  AND (:search='' OR instr(lower(name),lower(:search))>0 OR instr(lower(definition),lower(:search))>0
    OR (source='term' AND EXISTS (
      SELECT 1 FROM dictionary_suggestions s WHERE s.term_id=entries.id AND s.status='pending'
        AND (instr(lower(s.name),lower(:search))>0 OR instr(lower(s.definition),lower(:search))>0)
    )))
ORDER BY name,id,source LIMIT 51;
