UPDATE activation_notifications SET completed_at=:completed,last_error=:error,outcome=:outcome,
  lease_until=0,next_attempt_at=:next WHERE request_id=:id AND installation_id=:installation AND lease_id=:lease
RETURNING request_id;
