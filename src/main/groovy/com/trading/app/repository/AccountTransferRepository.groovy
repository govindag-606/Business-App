package com.trading.app.repository

import com.trading.app.entity.account.AccountTransfer
import com.trading.app.entity.ReconciliationStatus
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Repository

@Repository
interface AccountTransferRepository extends JpaRepository<AccountTransfer, Long> {
    List<AccountTransfer> findByFromAccountIdOrToAccountIdOrderByTransferDateDesc(Long fromId, Long toId)
    List<AccountTransfer> findByFromAccountIdAndReconciliationStatus(Long accountId, ReconciliationStatus status)
    List<AccountTransfer> findByToAccountIdAndReconciliationStatus(Long accountId, ReconciliationStatus status)
    List<AccountTransfer> findTop20ByOrderByTransferDateDesc()
}
