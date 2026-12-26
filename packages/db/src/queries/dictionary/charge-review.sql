INSERT INTO dictionary_ai_budget(singleton,day,attempts)
SELECT 1,:day,1 WHERE EXISTS (
  SELECT 1 FROM dictionary_ai_reviews WHERE term_id=:term AND claim=:claim
)
ON CONFLICT(singleton) DO UPDATE SET day=excluded.day,
  attempts=CASE WHEN day=excluded.day THEN attempts+1 ELSE 1 END;
