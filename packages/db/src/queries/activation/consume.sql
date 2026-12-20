UPDATE activation_credentials SET consumed_at=:now
WHERE request_id=:id AND consumed_at IS NULL AND changes()=1;
