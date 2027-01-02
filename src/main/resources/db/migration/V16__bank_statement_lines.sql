-- A bank statement line was kept only when a bill had the same total and the same date. Now every line is kept, belongs
-- to a bank account and is compared with the entries of that account. matched_ref names the vouchers the owner picked. An old line whose account
-- cannot be told keeps none and is not shown; reading the statement again brings it.
alter table transaction_reconciliation add column account_id bigint;
alter table transaction_reconciliation add column description varchar(500);
alter table transaction_reconciliation add column money_in boolean;
alter table transaction_reconciliation add column matched_ref varchar(1300);

update transaction_reconciliation r set account_id = (select p.account_id from payment_history p join account a on a.id = p.account_id where p.id = r.matched_payment_id and a.type = 'BANK');
update transaction_reconciliation r set account_id = (select min(p.account_id) from payment_history p join account a on a.id = p.account_id where p.transaction_id = r.transaction_id and a.type = 'BANK') where account_id is null;
update transaction_reconciliation r set account_id = (select case when count(*) = 1 then min(a.id) end from account a where a.firm_id = r.firm_id and a.type = 'BANK') where account_id is null;
update transaction_reconciliation r set matched_ref = case
    when exists (select 1 from journal_entry j where j.firm_id = r.firm_id and j.source_ref = 'payment:' || r.matched_payment_id) then 'payment:' || r.matched_payment_id
    else 'transaction:' || r.transaction_id end
 where matched_payment_id is not null;
update transaction_reconciliation set status = 'PENDING' where status = 'AMBIGUOUS' or (status = 'MATCHED' and matched_ref is null);
update transaction_reconciliation set status = 'UNMATCHED' where status = 'MANUAL_OVERRIDE';

alter table transaction_reconciliation drop constraint if exists FKa4iyr9jlpcnp8nbxte5c6wyhb;
alter table transaction_reconciliation drop constraint if exists FKh8nw51js4av314is3s6qoq2ty;
drop index if exists idx_txn_id;
alter table transaction_reconciliation drop column transaction_id;
alter table transaction_reconciliation drop column matched_payment_id;
alter table transaction_reconciliation add constraint fk_statement_line_account foreign key (account_id) references account(id);
create index if not exists ix_journal_entry_source_ref on journal_entry (source_ref);
