package com.trading.app.service
import groovy.transform.PackageScope

import com.trading.app.entity.Asset
import com.trading.app.entity.account.Account
import com.trading.app.entity.ledger.VoucherType
import com.trading.app.exception.ValidationException
import com.trading.app.repository.AccountRepository
import com.trading.app.repository.AssetRepository
import com.trading.app.repository.JournalLineRepository
import com.trading.app.security.TenantContext
import jakarta.validation.Validator
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.time.YearMonth

@Service
@Transactional
class AssetService {

    private static final Logger log = LoggerFactory.getLogger(AssetService.class)

    @PackageScope final AssetRepository assetRepository
    @PackageScope final Validator validator
    @PackageScope final JournalService journalService
    @PackageScope final AccountRepository accountRepository
    @PackageScope final FinancialYearService financialYearService
    @PackageScope final JournalLineRepository journalLineRepository

    AssetService(AssetRepository assetRepository, Validator validator,
                 JournalService journalService, AccountRepository accountRepository,
                 FinancialYearService financialYearService, JournalLineRepository journalLineRepository) {
        this.assetRepository = assetRepository
        this.validator = validator
        this.journalService = journalService
        this.accountRepository = accountRepository
        this.financialYearService = financialYearService
        this.journalLineRepository = journalLineRepository
    }

    List<Asset> getAll() {
        assetRepository.findAllByOrderByAcquiredOnDesc()
    }

    Asset getById(Long id) {
        assetRepository.findById(id).orElseThrow {
            new ValidationException("Asset not found: $id")
        }
    }

    Asset create(Asset asset, Long paidFromAccountId = null) {
        Long userId = TenantContext.getUserId()
        if (userId == null || userId == -1L) throw new IllegalStateException("No tenant context")
        asset.firmId = userId
        validate(asset)
        // A disposal voucher is posted only by dispose(); an asset saved as disposed would have none.
        if (asset.disposedOn != null) {
            throw new ValidationException("Save the asset first, then use Dispose on the Assets list; it posts the disposal voucher.")
        }
        requireOpenYear(asset, "add", asset.acquiredOn)
        if (paidFromAccountId != null) {
            AccountService.requireMoneyAccount(accountRepository.findById(paidFromAccountId).orElse(null), "Asset purchase")
        }
        def saved = assetRepository.save(asset)
        postJournalForAssetCreate(saved, paidFromAccountId)
        return saved
    }

    // Phase 4a: Asset purchase posts correctly.
    //   paidFromAccountId provided → Dr Fixed Assets / Cr <bank-or-cash>  (real cash purchase)
    //   null                        → Dr Fixed Assets / Cr Capital A/c    (owner contributed in kind)
    private void postJournalForAssetCreate(Asset asset, Long paidFromAccountId) {
        Account fixedAssets = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Fixed Assets")
        if (fixedAssets == null) {
            throw new ValidationException("Chart account 'Fixed Assets' not seeded. Restart app to run ChartOfAccountsSeeder.")
        }
        Account creditSide
        if (paidFromAccountId != null) {
            creditSide = accountRepository.findById(paidFromAccountId).orElse(null)
        } else {
            creditSide = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Capital A/c")
        }
        if (creditSide == null) {
            throw new ValidationException("Capital A/c not seeded. Restart app to run ChartOfAccountsSeeder.")
        }

        def lines = [
            journalService.debit (fixedAssets, asset.cost),
            journalService.credit(creditSide,  asset.cost)
        ]
        journalService.post(
            (paidFromAccountId != null ? VoucherType.PAYMENT : VoucherType.JOURNAL),
            asset.acquiredOn,
            "Asset acquired: ${asset.name}",
            lines,
            null,
            "asset:${asset.id}" as String,
            null
        )
    }

    // Posts straight-line depreciation for every held asset with a rate: this month and each earlier one nobody
    // recorded, on the last day of that month, so the books are those of an owner who pressed the button every month.
    // A month of a closed year stays as it is. Once per asset and month via sourceRef "assetDep:ID:YYYY-MM".
    //
    //   monthly amount = cost × rate% / 12, never more than what is left of the cost
    //   Dr Depreciation (EXPENSE) / Cr Fixed Assets (ASSET)
    /** @return the number of months posted, over all assets */
    int recordDepreciation() {
        LocalDate today = LocalDate.now()
        Account fixedAssets = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Fixed Assets")
        Account depExpense  = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Depreciation")
        if (fixedAssets == null || depExpense == null) return 0

        accountRepository.findByIdForUpdate(fixedAssets.id)      // the button pressed twice at once
        int posted = 0
        getAll().each { Asset a ->
            if (a.depreciationRatePercent == null || a.depreciationRatePercent <= 0.0G) return
            if (a.disposedOn != null) return
            if (a.acquiredOn != null && today.isBefore(a.acquiredOn)) return
            BigDecimal monthly = a.cost.multiply(a.depreciationRatePercent)
                                        .divide(new BigDecimal("1200"), 2, java.math.RoundingMode.HALF_UP)
            BigDecimal left = journalLineRepository.sumForAsset(fixedAssets.id, "asset:${a.id}" as String, "assetDep:${a.id}:" as String)
            Set<String> done = journalService.journalEntryRepository.findBySourceRefStartingWith("assetDep:${a.id}:" as String)*.sourceRef as Set
            for (YearMonth month = YearMonth.from(a.acquiredOn ?: today); !month.isAfter(YearMonth.from(today)); month = month.plusMonths(1)) {
                LocalDate date = [month.atEndOfMonth(), today].min()
                String ref = "assetDep:${a.id}:${month}" as String
                BigDecimal amount = [monthly, left].min()
                if (ref in done || amount.signum() <= 0 || financialYearService.isClosed(financialYearService.calculateFinancialYear(date))) continue
                journalService.post(
                    VoucherType.JOURNAL, date,
                    "Depreciation ${month}: ${a.name}",
                    [ journalService.debit (depExpense,  amount),
                      journalService.credit(fixedAssets, amount) ],
                    null, ref, null
                )
                left -= amount
                posted++
            }
        }
        return posted
    }

    // Local helper to avoid injecting one more repository just for depreciation idempotency check.
    private List journalEntryRepositorySafeFindBySourceRef(String ref) {
        // reuse journalService's underlying repo via its package-scope field would be cleaner,
        // but to keep this file self-contained we delegate through a tiny shim.
        return journalService.journalEntryRepository.findBySourceRef(ref)
    }

    Asset update(Long id, Asset details) {
        def asset = getById(id)
        // F8b: block edits whose effect would touch a closed FY. The acquisition journal is dated
        // acquiredOn, so if either the current acquiredOn OR the new one sits in a closed FY, the
        // re-post below would mutate closed books. Owner decision 2026-12-30: refuse.
        requireOpenYear(asset, "edit", asset.acquiredOn, details.acquiredOn)
        // A disposal voucher is posted only by dispose(); changing the date here would leave the books without one.
        if (details.disposedOn != asset.disposedOn) {
            throw new ValidationException("Disposal date cannot be changed by editing. Use Dispose on the Assets list; it posts the disposal voucher.")
        }
        // The sale was booked against this cost; changing it now would leave the difference in Fixed Assets.
        if (asset.disposedOn != null && (asset.cost.compareTo(details.cost ?: 0.0G) != 0 || asset.acquiredOn != details.acquiredOn)) {
            throw new ValidationException("Asset '${asset.name}' was disposed on ${asset.disposedOn}; its cost and purchase date can no longer be changed.")
        }
        asset.name = details.name
        asset.acquiredOn = details.acquiredOn
        asset.cost = details.cost
        asset.depreciationRatePercent = details.depreciationRatePercent
        asset.disposedOn = details.disposedOn
        asset.description = details.description
        asset.lastUpdated = new Date()
        validate(asset)
        def saved = assetRepository.save(asset)
        // Re-post journal on edit so Day Book / Balance Sheet reflect new cost, keeping the original paying account.
        Long paidFromAccountId = originalPaidFromAccountId(id)
        journalService.deleteBySourceRef("asset:${id}" as String)
        postJournalForAssetCreate(saved, paidFromAccountId)
        return saved
    }

    // Credit account of the asset's purchase voucher when it was paid from cash/bank (PAYMENT); null = Capital A/c.
    private Long originalPaidFromAccountId(Long id) {
        def entry = journalEntryRepositorySafeFindBySourceRef("asset:${id}" as String).find()
        if (entry?.voucherType != VoucherType.PAYMENT) return null
        return entry.lines.find { it.credit?.signum() > 0 }?.account?.id
    }

    // Same rule as bills, payments, expenses and income: nothing dated in a closed year is added, changed or removed.
    private void requireOpenYear(Asset asset, String action, LocalDate... dates) {
        dates.findAll { it != null }.each { d ->
            String fy = financialYearService.calculateFinancialYear(d)
            if (financialYearService.isClosed(fy)) {
                throw new ValidationException(
                    "Cannot ${action} asset '${asset.name}': ${d} falls in closed financial year ${fy}. " +
                    "Pass an adjustment in the current FY instead.")
            }
        }
    }

    void delete(Long id) {
        // Load through getById so a bad id surfaces a ValidationException ("Asset not found: $id")
        // instead of a 500 from EmptyResultDataAccessException. Also honors tenant isolation.
        def asset = getById(id)
        requireOpenYear(asset, "delete", asset.acquiredOn, asset.disposedOn)
        journalService.deleteBySourceRef("asset:${id}" as String)
        journalService.deleteBySourceRef("assetDispose:${id}" as String)
        journalService.journalEntryRepository.findBySourceRefStartingWith("assetDep:${id}:" as String)
            .collect { it.sourceRef }.unique()
            .each { journalService.deleteBySourceRef(it as String) }
        assetRepository.delete(asset)
    }

    /**
     * Dispose of an asset — sold or scrapped. Posts the disposal journal and marks disposedOn.
     *
     *   Dr  <bank/cash account>        proceeds                 (if proceeds > 0; omitted for scrap)
     *   Dr  Depreciation               carried − bookValue      (months nobody recorded)
     *   Dr  Loss on Sale of Assets     bookValue − proceeds     (if proceeds < bookValue)
     *   Cr  Fixed Assets               carried                  (asset removed from books)
     *   Cr  Gain on Sale of Assets     proceeds − bookValue     (if proceeds > bookValue)
     *
     * carried = purchase less depreciation recorded so far, i.e. what Fixed Assets still holds for it; all of it
     * leaves. bookValue = Asset.valueAt(disposedOn), never above carried. sourceRef "assetDispose:${id}".
     *
     * @param bankAccountId Cash/Bank account that received proceeds; nullable if proceeds == 0 (scrap).
     */
    Asset dispose(Long id, LocalDate disposedOn, BigDecimal proceeds, Long bankAccountId) {
        def asset = getById(id)
        if (disposedOn == null) throw new ValidationException("Disposal date is required.")
        if (disposedOn.isAfter(LocalDate.now())) throw new ValidationException("Disposal date cannot be in the future.")
        if (asset.disposedOn != null) {
            throw new ValidationException("Asset '${asset.name}' is already marked disposed on ${asset.disposedOn}.")
        }
        if (asset.acquiredOn != null && disposedOn.isBefore(asset.acquiredOn)) {
            throw new ValidationException("Disposal date cannot be before acquisition date.")
        }
        String disposalFy = financialYearService.calculateFinancialYear(disposedOn)
        if (financialYearService.isClosed(disposalFy)) {
            throw new ValidationException("Cannot dispose an asset in closed financial year ${disposalFy}.")
        }
        BigDecimal procAmount = proceeds ?: 0.0G
        if (procAmount.signum() < 0) throw new ValidationException("Proceeds cannot be negative.")

        Account bank = null
        if (procAmount.signum() > 0) {
            if (bankAccountId == null) {
                throw new ValidationException("Proceeds require a bank or cash account.")
            }
            bank = AccountService.requireMoneyAccount(accountRepository.findById(bankAccountId).orElse(null), "Asset sale")
        }

        Account fixedAssets = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Fixed Assets")
        Account gainAcc     = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Gain on Sale of Assets")
        Account lossAcc     = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Loss on Sale of Assets")
        if (fixedAssets == null || gainAcc == null || lossAcc == null) {
            throw new ValidationException(
                "Chart of accounts not seeded: Fixed Assets / Gain on Sale / Loss on Sale missing. " +
                "Restart app to run ChartOfAccountsSeeder."
            )
        }

        Account depreciation = accountRepository.findFirstByIsSystemTrueAndAccountHolderName("Depreciation")
        BigDecimal carried = journalLineRepository.sumForAsset(fixedAssets.id, "asset:${id}" as String, "assetDep:${id}:" as String).max(0.0G)
        BigDecimal bookValue = asset.valueAt(disposedOn).min(carried)
        BigDecimal unrecorded = carried - bookValue
        BigDecimal gain = procAmount.subtract(bookValue)

        def lines = []
        if (procAmount.signum() > 0) lines << journalService.debit(bank, procAmount)
        if (unrecorded.signum() > 0) lines << journalService.debit(depreciation, unrecorded)
        if (gain.signum() < 0)       lines << journalService.debit(lossAcc, gain.abs())
        if (carried.signum() > 0)    lines << journalService.credit(fixedAssets, carried)
        if (gain.signum() > 0)       lines << journalService.credit(gainAcc, gain)

        // Nothing-to-post edge case (fully depreciated asset discarded with no proceeds): the
        // asset carries book value 0 and proceeds 0, so there's no journal to write. Still mark
        // the asset disposed so it falls out of future reports.
        if (!lines.isEmpty()) {
            journalService.post(
                VoucherType.JOURNAL,
                disposedOn,
                "Asset disposed: ${asset.name} (book ₹${bookValue}, proceeds ₹${procAmount})",
                lines,
                null,
                "assetDispose:${id}" as String,
                null
            )
        }

        asset.disposedOn = disposedOn
        asset.lastUpdated = new Date()
        return assetRepository.save(asset)
    }

    // Total book value of all held assets as of today, used by Balance Sheet
    BigDecimal totalBookValue(LocalDate asOf = LocalDate.now()) {
        getAll().sum { it.valueAt(asOf) } ?: 0.0G
    }

    private void validate(Asset asset) {
        if (asset.disposedOn != null && asset.acquiredOn != null && asset.disposedOn.isBefore(asset.acquiredOn)) {
            throw new ValidationException("Disposal date cannot be before acquisition date.")
        }
        def violations = validator.validate(asset)
        if (!violations.isEmpty()) {
            throw new ValidationException(violations.collect { "${it.propertyPath}: ${it.message}" }.join("; "))
        }
    }
}
