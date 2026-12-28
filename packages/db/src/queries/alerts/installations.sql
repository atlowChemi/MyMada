SELECT installation_id FROM user_devices
-- Unary + keeps SQLite on the owner's primary key instead of paging through every Admin device.
WHERE user_uid=:uid AND installation_id>:after AND +app='admin'
ORDER BY installation_id LIMIT 25;
