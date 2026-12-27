-- A publication during or after inference makes the comparison incomplete.
SELECT r.duplicates FROM dictionary_ai_reviews r
JOIN dictionary_page_generation g ON g.id=1
WHERE r.suggestion_id=:suggestion AND json_extract(r.duplicates,'$.generation')=g.generation
AND NOT EXISTS (
  SELECT 1 FROM json_each(r.duplicates,'$.matches') m
  WHERE NOT EXISTS (
    SELECT 1 FROM dictionary_terms t WHERE t.id=json_extract(m.value,'$.id')
    AND t.current_revision_id=json_extract(m.value,'$.revision') AND t.retired_operation_id IS NULL
  )
);
