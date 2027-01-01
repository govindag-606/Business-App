-- V10 made the firm a row of its own but left these two links on the owner's login. Where no login has the firm's number,
-- adding staff and restoring a backup failed, and a login with another firm's number could not be removed.
alter table user_capability  drop constraint if exists fk_user_capability_owner;
alter table permission_audit drop constraint if exists fk_permission_audit_owner;
