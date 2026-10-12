package com.trading.app.repository

import com.trading.app.entity.account.AccountTransfer
import com.trading.app.entity.ReconciliationStatus
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository

@Repository
interface AccountTransferRepository extends JpaRepository<AccountTransfer, Long> {
    List<AccountTransfer> findByFromAccountIdOrToAccountIdOrderByTransferDateDesc(Long fromId, Long toId)
    List<AccountTransfer> findByFromAccountIdAndReconciliationStatus(Long accountId, ReconciliationStatus status)
    List<AccountTransfer> findByToAccountIdAndReconciliationStatus(Long accountId, ReconciliationStatus status)
    List<AccountTransfer> findTop20ByOrderByTransferDateDesc()

    @Query("SELECT COALESCE(SUM(t.amount), 0) FROM AccountTransfer t WHERE t.toAccount.id = :accountId")
    BigDecimal sumIncomingByAccountId(@Param("accountId") Long accountId)

    @Query("SELECT COALESCE(SUM(t.amount), 0) FROM AccountTransfer t WHERE t.fromAccount.id = :accountId")
    BigDecimal sumOutgoingByAccountId(@Param("accountId") Long accountId)

    long countByFromAccountIdOrToAccountId(Long fromId, Long toId)
}
