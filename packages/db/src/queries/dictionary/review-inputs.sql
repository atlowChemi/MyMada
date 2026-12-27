SELECT t.name,t.definition,s.name AS edit_name,s.definition AS edit_definition,s.id AS edit_id,NULL AS generation
FROM dictionary_ai_reviews r JOIN dictionary_terms t ON t.id=r.term_id
JOIN dictionary_suggestions s INDEXED BY dictionary_suggestions_term ON s.term_id=r.term_id
WHERE r.claim=:claim AND s.status='pending'
UNION ALL
SELECT NULL,NULL,s.name,s.definition,s.id,g.generation
FROM dictionary_ai_reviews r JOIN dictionary_suggestions s ON s.id=r.suggestion_id
LEFT JOIN dictionary_page_generation g ON g.id=1
WHERE r.claim=:claim AND s.status='pending'
ORDER BY edit_id LIMIT 8;
