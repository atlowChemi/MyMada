create index alert_viewers ON user_permissions(user_uid) WHERE permission='alert:view';
