UPDATE dictionary_ai_reviews SET verdict=:verdict,evaluated_at=:now,
duplicates=coalesce(:duplicates::nullable(text),duplicates)
WHERE claim=:claim AND verdict IS NULL
AND (term_id IS NOT NULL OR json_extract(:verdict,'$.recommendation')<>'keep');
