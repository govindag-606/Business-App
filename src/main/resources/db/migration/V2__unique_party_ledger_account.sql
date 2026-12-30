-- Prevent two party-ledger accounts for the same (firm, party). Closes the race in PartyLedgerAccountService.getOrCreateForParty (NEW-I).
-- H2 2.x treats NULL as distinct in unique constraints, so rows with party_id IS NULL (system / cash / bank accounts) are not affected.
create unique index if not exists ux_account_owner_party on account (owner_user_id, party_id);
