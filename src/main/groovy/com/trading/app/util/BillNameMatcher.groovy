package com.trading.app.util

/**
 * NEW7 split off BillTextParser (owner-approved 2026-12-30): name normalisation,
 * Levenshtein distance and fuzzy match for comparing a firm name printed on a
 * scanned bill against the firm's own name in settings. Kept as a stateless
 * utility so both BillTextParser and BillImportService can call it directly.
 */
class BillNameMatcher {

    static String normalizeName(String s) {
        if (!s) return ""
        def normalized = s.toLowerCase()
            .replaceAll(/\s+/, " ")
            .trim()
        normalized = normalized
            .replaceAll(/(private\s+limited|pvt\.?\s*ltd\.?)/, "pvt ltd")
            .replaceAll(/(limited\s+liability\s+company|llc)/, "llc")
            .replaceAll(/\b(shri|shree|shrim|sh)\b/, "shri")
            .replaceAll(/\b(shrimati|smt|ms)\b/, "smt")
            .replaceAll(/\b(and|&)\b/, "and")
            .replaceAll(/[,.]/, "")
        return normalized.replaceAll(/\s+/, " ").trim()
    }

    /** Levenshtein edit distance between two strings. */
    static int levenshteinDistance(String a, String b) {
        if (!a) return b?.length() ?: 0
        if (!b) return a?.length() ?: 0
        int[][] dp = new int[a.length() + 1][b.length() + 1]
        for (int i = 0; i <= a.length(); i++) dp[i][0] = i
        for (int j = 0; j <= b.length(); j++) dp[0][j] = j
        for (int i = 1; i <= a.length(); i++) {
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1
                dp[i][j] = Math.min(
                    Math.min(dp[i - 1][j] + 1, dp[i][j - 1] + 1),
                    dp[i - 1][j - 1] + cost
                )
            }
        }
        return dp[a.length()][b.length()]
    }

    /** True when two names match within ≤2 edits or ≤5% of the shorter length, after normalisation. */
    static boolean fuzzyNameMatch(String extracted, String expected) {
        if (!extracted || !expected) return false
        def ex = normalizeName(extracted)
        def exp = normalizeName(expected)
        if (ex == exp) return true
        int dist = levenshteinDistance(ex, exp)
        int maxDist = Math.max(2, Math.ceil(Math.min(ex.length(), exp.length()) * 0.05).toInteger())
        return dist <= maxDist
    }
}
