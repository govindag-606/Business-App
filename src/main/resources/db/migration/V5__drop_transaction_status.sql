-- #15 (owner-approved 2026-12-30): TransactionStatus enum only ever held the single value 'ACTIVE'.
-- Drop the column; the Groovy entity field + enum class + test are removed in the same commit.

alter table transaction drop column if exists status;
