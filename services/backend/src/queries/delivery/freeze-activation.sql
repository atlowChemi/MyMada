UPDATE activation_emails SET encrypted_payload=:payload WHERE request_id=:id AND lease_id=:lease;
