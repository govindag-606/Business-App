alter table income add column if not exists reference_number varchar(100);
alter table income add column if not exists remarks varchar(500);
alter table expense add column if not exists reference_number varchar(100);
alter table expense add column if not exists remarks varchar(500);
