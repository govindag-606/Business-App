-- Value of the stock on hand, the same figure the Inventory ledger carries (average_price is rounded for display).
alter table inventory add column if not exists stock_value numeric(38,2);
update inventory set stock_value = quantity * average_price where stock_value is null;
