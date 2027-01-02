package com.trading.app.util

import com.trading.app.repository.AssetRepository
import org.springframework.stereotype.Component

/** The 8 places of the menu in layout.html, called there as @menu. */
@Component("menu")
class Menu {

    private static final Map<String, List<String>> PLACES = [
        parties : ['/parties'],
        money   : ['/accounts', '/expenses', '/income', '/assets', '/loan-receive', '/loan-repay', '/loans', '/transfers', '/reconciliation'],
        stock   : ['/products', '/inventory'],
        reports : ['/reports', '/pnl', '/balance-sheet', '/trial-balance', '/day-book', '/daily-ledger', '/account-ledger'],
        settings: ['/settings', '/firm', '/backup', '/me']
    ].asImmutable()

    private final AssetRepository assetRepository

    Menu(AssetRepository assetRepository) { this.assetRepository = assetRepository }

    /** type: what the address or the opened bill says (SALE, RECEIVED, CREDIT and their opposites). Null when the page has no place, like the search. */
    String placeOf(String path, String type) {
        if (path == null) return null
        if (path == '/') return 'home'
        if (under(path, '/transactions/import-bill')) return 'purchases'
        if (['/transactions', '/cash-payments', '/credit-debit-notes'].any { under(path, it) }) {
            if (type in ['PURCHASE', 'PAID', 'DEBIT']) return 'purchases'
            return under(path, '/cash-payments') && !type ? 'money' : 'sales'
        }
        return PLACES.find { place, roots -> roots.any { under(path, it) } }?.key
    }

    /** Machines stand in the menu once the firm has one; until then the page of cash and bank leads there. */
    boolean hasMachines() { assetRepository.count() > 0 }

    private static boolean under(String path, String root) { path == root || path.startsWith(root + '/') }
}
