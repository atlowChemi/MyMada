INSERT INTO invitation_emails(request_id,encrypted_payload,created_at,queued_at)
SELECT :id,:payload,:now,:now WHERE changes()=1;
