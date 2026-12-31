-- L46c: Credit / Debit Notes. Separate numbering, references original invoice.
create table if not exists credit_debit_note (
    id                         bigint auto_increment primary key,
    owner_user_id              bigint      not null,
    note_type                  varchar(10) not null,
    note_number                varchar(32) not null,
    original_transaction_id    bigint,
    party_id                   bigint,
    note_date                  date        not null,
    amount                     decimal(18,2) not null,
    reason                     varchar(500) not null,
    financial_year             varchar(10),
    date_created               timestamp   not null default current_timestamp,
    last_updated               timestamp   not null default current_timestamp,
    version                    bigint      not null default 0
);

create index if not exists ix_cdn_tenant_date  on credit_debit_note(owner_user_id, note_date);
create index if not exists ix_cdn_tenant_type  on credit_debit_note(owner_user_id, note_type);
create index if not exists ix_cdn_original_tx  on credit_debit_note(original_transaction_id);
create unique index if not exists uk_cdn_tenant_number
    on credit_debit_note(owner_user_id, note_number);
