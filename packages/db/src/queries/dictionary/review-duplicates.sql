-- A publication during or after inference makes the comparison incomplete.
SELECT r.duplicates, (
  SELECT json_group_array(json_object('id',t.id,'current_revision_id',t.current_revision_id,
    'name',t.name,'definition',t.definition))
  FROM json_each(r.duplicates,'$.matches') m
  JOIN dictionary_terms t ON t.id=json_extract(m.value,'$.id')
    AND t.current_revision_id=json_extract(m.value,'$.revision') AND t.retired_operation_id IS NULL
) AS candidates FROM dictionary_ai_reviews r
JOIN dictionary_page_generation g ON g.id=1
WHERE r.suggestion_id=:suggestion AND json_extract(r.duplicates,'$.generation')=g.generation;
