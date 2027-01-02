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

    /** How alike two product names are, 0 to 1: "Ref. Soya" and "Soya Refined Oil" have all the words of the shorter one in common. */
    static BigDecimal productLikeness(String onBill, String ours) {
        def (int a, int b, int same) = wordsInCommon(onBill, ours)
        if (!same) return 0.0G
        BigDecimal share = same / (a + b - same)
        // all words of the shorter name are in the longer one: nearly the same
        return same == Math.min(a, b) ? 0.7G + 0.3G * share : share.min(0.6G)
    }

    /**
     * True when our product may be taken for the one on the bill without asking: the same words, or all words of one in the other and HSN codes that agree.
     * Without codes "Mustard Oil" could be our "Mustard Oil Cake".
     */
    static boolean sameProduct(String onBill, String ours, Boolean sameHsn) {
        def (int a, int b, int same) = wordsInCommon(onBill, ours)
        return same && (same == a && same == b || same == Math.min(a, b) && sameHsn)
    }

    /** HSN codes have 2, 4, 6 or 8 digits, each pair closer than the one before: 1507 and 15079010 agree, 1507 and 1514 do not. Null = cannot be told (15071000 and 15079010, or one is missing). */
    static Boolean sameHsn(String a, String b) {
        String one = a?.trim(), two = b?.trim()
        if (!one || !two) return null
        if (one.startsWith(two) || two.startsWith(one)) return true
        return one.take(4) == two.take(4) ? null : false
    }

    /** Words of the first name, words of the second, and how many they share. */
    private static List<Integer> wordsInCommon(String onBill, String ours) {
        def words = { String s -> s.toLowerCase().replaceAll(/(?<=\b\p{L})\.(?=\p{L}\b)/, "").replaceAll(/(?<=\d)(?=[a-z])|(?<=[a-z])(?=\d)/, " ").split(/[^\p{L}\d]+/).findAll() }
        List<String> a = words(onBill ?: ""), b = words(ours ?: ""), left = new ArrayList(b)
        int exact = 0, shortened = 0
        def taken = { Closure<Boolean> alike -> int i = left.findIndexOf(alike); if (i >= 0) left.remove(i); i >= 0 }
        List<String> rest = a.findAll { w -> taken { o -> w == o || (w.length() > 4 && o.length() > 4 && w[0] == o[0] && !(w =~ /\d/) && levenshteinDistance(w, o) <= 1) } ? !(++exact) : true }
        // "Ref." for "Refined" counts only next to a word that is the same: "Pan" is not "Paneer".
        if (exact) rest.each { w -> if (w.length() > 2 && !(w =~ /\d/) && taken { o -> o.length() > 2 && (w.startsWith(o) || o.startsWith(w)) }) shortened++ }
        return [a.size(), b.size(), exact + shortened]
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
