-- Walk-in customer support (phase 1):
--   party.is_walk_in       marks the per-firm internal walk-in party (hidden from UI)
--   transaction.customer_name   name shown on receipt (snapshot of party.name for regular parties;
--                                typed text for walk-ins)
--   transaction.customer_phone  optional phone, meaningful only for walk-in sales
-- A walk-in party is auto-seeded per existing firm so every historical firm has an FK target
-- to attach future walk-in transactions to.

ALTER TABLE party ADD COLUMN IF NOT EXISTS is_walk_in BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE transaction ADD COLUMN IF NOT EXISTS customer_name VARCHAR(200);
ALTER TABLE transaction ADD COLUMN IF NOT EXISTS customer_phone VARCHAR(20);

-- Backfill customer_name for existing rows: snapshot party.name at migration time
UPDATE transaction t
   SET customer_name = (SELECT p.name FROM party p WHERE p.id = t.party_id)
 WHERE customer_name IS NULL;

ALTER TABLE transaction ALTER COLUMN customer_name SET NOT NULL;

-- Seed one walk-in party per existing firm owner (FIRM_ADMIN owners only, excluding sub-users).
-- Unique constraint uk_party_owner_name ensures only one "Walk-in Customer" per firm.
INSERT INTO party (
    owner_user_id, name, type, category,
    is_walk_in,
    current_balance, advance_received, advance_given, opening_balance,
    date_created, last_updated, version
)
SELECT u.id,
       'Walk-in Customer',
       'BUYER',
       'INDIVIDUAL',
       TRUE,
       0, 0, 0, 0,
       CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0
  FROM app_user u
 WHERE u.role = 'FIRM_ADMIN'
   AND u.parent_firm_user_id IS NULL
   AND u.deleted_at IS NULL
   AND NOT EXISTS (
       SELECT 1 FROM party p
        WHERE p.owner_user_id = u.id
          AND p.is_walk_in = TRUE
   );
