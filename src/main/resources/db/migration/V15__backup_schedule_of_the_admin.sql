-- The admin's own backup schedule is a settings row with firm_id -1, which is no firm, so V10's link refused it
-- and the automatic backup could not be switched on.
alter table firm_settings drop constraint if exists fk_firm_settings_firm;
