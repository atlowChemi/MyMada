UPDATE alert_deliveries SET lease=NULL,outcome=:outcome,due_at=:next::nullable(integer),
  finished_at=CASE WHEN :next::nullable(integer) IS NULL THEN :now ELSE NULL END
WHERE id=:id AND lease=:lease;
