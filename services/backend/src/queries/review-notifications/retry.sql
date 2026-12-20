UPDATE review_notifications SET next_attempt_at=:next,lease_id=NULL WHERE id=:id AND lease_id=:lease;
