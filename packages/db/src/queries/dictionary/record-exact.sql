UPDATE dictionary_ai_reviews SET duplicates=:duplicates
WHERE claim=:claim AND verdict IS NULL AND suggestion_id IS NOT NULL;
