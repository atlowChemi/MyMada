SELECT t.name,t.definition,s.name AS edit_name,s.definition AS edit_definition
FROM dictionary_ai_reviews r JOIN dictionary_terms t ON t.id=r.term_id
JOIN dictionary_suggestions s INDEXED BY dictionary_suggestions_term ON s.term_id=r.term_id
WHERE r.term_id=:term AND r.claim=:claim AND s.status='pending'
ORDER BY s.id LIMIT 8;
