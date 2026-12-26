SELECT s.term_id FROM dictionary_suggestions s
WHERE s.id=:id AND s.term_id IS NOT NULL AND EXISTS (
  SELECT 1 FROM dictionary_suggestions WHERE term_id=s.term_id AND status='pending'
);
