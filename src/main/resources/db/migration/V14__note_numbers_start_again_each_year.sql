-- Notes are numbered CN-0001, DN-0001 from 1 April each year, but a number was allowed only once per firm,
-- so the first note of a second year was refused.
drop index if exists ux_cdn_tenant_number;
drop index if exists uk_cdn_tenant_number;
create unique index uk_cdn_tenant_number on credit_debit_note(firm_id, financial_year, note_number);
