CREATE INDEX dictionary_directory ON dictionary_terms(name COLLATE NOCASE,id) WHERE retired_operation_id IS NULL;
CREATE INDEX dictionary_directory_creations ON dictionary_suggestions(name COLLATE NOCASE,id) WHERE status='pending' AND term_id IS NULL;
CREATE INDEX dictionary_directory_retired ON dictionary_terms(name COLLATE NOCASE,id) WHERE retired_operation_id IS NOT NULL;
