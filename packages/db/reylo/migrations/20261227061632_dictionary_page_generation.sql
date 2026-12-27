drop trigger dictionary_term_insert_sync;
drop trigger dictionary_term_update_sync;
CREATE TABLE dictionary_page_generation (
  id INTEGER PRIMARY KEY CHECK(id=1),
  generation INTEGER NOT NULL
) STRICT;
INSERT INTO dictionary_page_generation(id,generation) VALUES(1,0);
CREATE TRIGGER dictionary_term_insert_sync AFTER INSERT ON dictionary_terms BEGIN
  UPDATE dictionary_page_generation SET generation=generation+1 WHERE id=1;
  INSERT INTO dictionary_sync_outbox(table_name,row_id) VALUES('dictionary_terms',NEW.id);
END;
CREATE TRIGGER dictionary_term_update_sync AFTER UPDATE ON dictionary_terms BEGIN
  UPDATE dictionary_page_generation SET generation=generation+1 WHERE id=1;
  INSERT INTO dictionary_sync_outbox(table_name,row_id) VALUES('dictionary_terms',NEW.id);
END;
