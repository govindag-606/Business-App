-- A note's own share of the bill: goods that came or went back, GST, and the bill's round-off.
alter table credit_debit_note add column if not exists quantity   numeric(38,2) default 0 not null;
alter table credit_debit_note add column if not exists gst_amount numeric(38,2) default 0 not null;
alter table credit_debit_note add column if not exists round_off  numeric(38,2) default 0 not null;

-- Paise added to or taken off a sale so that the bill is a whole number of rupees, as it is printed.
-- Empty = saved before this existed: the books have the paise, the invoice was printed without them.
alter table transaction add column if not exists round_off numeric(38,2);
-- Set when the bill was cancelled: it keeps its number and counts for nothing.
alter table transaction add column if not exists cancelled_at timestamp(6);

-- Empty = to be worked out again from the bills. The app does it for every product when it starts.
update inventory set stock_value = null;
