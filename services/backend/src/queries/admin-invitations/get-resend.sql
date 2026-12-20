SELECT id FROM invitation_operations
WHERE invitation_id=:id AND id=:op AND action='resend' AND actor_uid=:actor;
