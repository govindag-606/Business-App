ALTER TABLE transaction ADD COLUMN IF NOT EXISTS payment_terms varchar(100);
ALTER TABLE transaction ADD COLUMN IF NOT EXISTS due_date date;
ALTER TABLE transaction ADD COLUMN IF NOT EXISTS eway_bill_number varchar(20);
