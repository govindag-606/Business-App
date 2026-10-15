package com.trading.app.entity.account

enum AccountType {
    CASH,
    BANK,
    LIABILITY  // Loan payable (bank loan, hand loan, proprietor loan). openingBalance = amount owed at start.
               // computeBalance returns "amount still owed" by flipping inflow/outflow signs:
               //   repayment  → AccountTransfer FROM cash/bank TO this account → reduces amount owed
               //   borrowing  → AccountTransfer FROM this account TO cash/bank → increases amount owed
}
