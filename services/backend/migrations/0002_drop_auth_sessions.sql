-- Firebase Admin rechecks server-derived claims; bearer-token storage is no longer used.
DROP TABLE IF EXISTS auth_sessions;
