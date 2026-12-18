CREATE TABLE admin_directory_generation (
  id INTEGER PRIMARY KEY CHECK (id=1),
  revision INTEGER NOT NULL DEFAULT 0
) STRICT;

INSERT INTO admin_directory_generation(id) VALUES(1);

CREATE TRIGGER directory_user_insert AFTER INSERT ON users
BEGIN UPDATE admin_directory_generation SET revision=revision+1 WHERE id=1; END;

CREATE TRIGGER directory_user_update AFTER UPDATE ON users
BEGIN UPDATE admin_directory_generation SET revision=revision+1 WHERE id=1; END;

CREATE TRIGGER directory_user_delete AFTER DELETE ON users
BEGIN UPDATE admin_directory_generation SET revision=revision+1 WHERE id=1; END;

CREATE TRIGGER directory_permission_insert AFTER INSERT ON user_permissions
BEGIN UPDATE admin_directory_generation SET revision=revision+1 WHERE id=1; END;

CREATE TRIGGER directory_permission_delete AFTER DELETE ON user_permissions
BEGIN UPDATE admin_directory_generation SET revision=revision+1 WHERE id=1; END;

CREATE TRIGGER directory_invitation_insert AFTER INSERT ON admin_invitations
BEGIN UPDATE admin_directory_generation SET revision=revision+1 WHERE id=1; END;

CREATE TRIGGER directory_invitation_update AFTER UPDATE ON admin_invitations
BEGIN UPDATE admin_directory_generation SET revision=revision+1 WHERE id=1; END;

CREATE TRIGGER directory_invitation_delete AFTER DELETE ON admin_invitations
BEGIN UPDATE admin_directory_generation SET revision=revision+1 WHERE id=1; END;

CREATE TRIGGER directory_email_insert AFTER INSERT ON invitation_emails
BEGIN UPDATE admin_directory_generation SET revision=revision+1 WHERE id=1; END;

CREATE TRIGGER directory_email_update AFTER UPDATE OF sent_at,last_error,resend_count ON invitation_emails
BEGIN UPDATE admin_directory_generation SET revision=revision+1 WHERE id=1; END;

CREATE TRIGGER directory_email_delete AFTER DELETE ON invitation_emails
BEGIN UPDATE admin_directory_generation SET revision=revision+1 WHERE id=1; END;
