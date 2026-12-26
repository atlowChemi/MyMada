UPDATE dictionary_ai_reviews SET verdict=:verdict,evaluated_at=:now
WHERE term_id=:term AND claim=:claim AND verdict IS NULL;
