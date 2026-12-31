-- Owner-approved: forced change-password after first login for seeded admin.
alter table app_user add column if not exists must_change_password boolean not null default false;
