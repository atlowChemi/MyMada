SELECT EXISTS(SELECT 1 FROM access_sync_outbox) AS access,
       EXISTS(SELECT 1 FROM chat_sync_outbox) AS chat,
       EXISTS(SELECT 1 FROM dictionary_sync_outbox) AS dictionary;
