package com.trading.app.entity.party

enum PartyType {
    SUPPLIER,
    BUYER,
    BOTH,
    PROPRIETOR  // Owner of the firm. Exactly one per tenant; auto-created on firm settings save.
                // Not valid for SALE or PURCHASE transactions. Opening balance = owner capital.
                // Advances/payments against this party represent capital contributions / drawings.
}
