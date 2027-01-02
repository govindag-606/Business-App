package com.trading.app.util

/** Units as bills write them, and how one of weight or volume turns into another. */
class UnitOfMeasure {

    static final Map<String, String> SPELLINGS = [
        KG: "kg kgs kgm kgms kilo kilos kilogram kilograms", GM: "gm gms gram grams", QTL: "qtl qtls qntl quintal quintals", MT: "mt mts mton ton tons tonne tonnes",
        LTR: "ltr ltrs lt lts litre litres liter liters", ML: "ml mls", KL: "kl kltr", TIN: "tin tins", PCS: "pcs pc piece pieces", NOS: "nos no", UNIT: "unit units", BOX: "box boxes",
        BAG: "bag bags", PACK: "pack packs pkt pkts packet packets", SET: "set sets", DOZ: "doz dozen dozens", CTN: "ctn ctns carton cartons crt", BOTTLE: "bottle bottles btl btls",
        MTR: "mtr mtrs meter meters metre metres", FT: "ft feet", BUNDLE: "bundle bundles bdl bdls", CAN: "can cans", DRUM: "drum drums", JAR: "jar jars", POUCH: "pouch pouches",
        CASE: "case cases", ROLL: "roll rolls", PAIR: "pair pairs prs"
    ].collectEntries { unit, all -> all.split(" ").collectEntries { [it, unit] } }

    static final List<Map<String, BigDecimal>> KINDS = [[GM: 0.001G, KG: 1.0G, QTL: 100.0G, MT: 1000.0G], [ML: 0.001G, LTR: 1.0G, KL: 1000.0G]]

    /** KG for "Kgs."; null when it is no unit. */
    static String of(String text) { SPELLINGS[text?.toLowerCase()?.replaceAll(/[^a-z]/, "")] }

    /** PCS, NOS and UNIT are one; a unit this app does not know is compared as it is written. */
    static boolean same(String from, String to) {
        def key = { String u -> String k = of(u) ?: (u ?: "").replaceAll(/[^\p{L}]/, "").toUpperCase(); k in ["PCS", "NOS", "UNIT"] ? "PCS" : k }
        return key(from) == key(to)
    }

    /** How many of `to` are in one `from`: 1000 for MT to KG. Null when they are the same or do not turn into each other. */
    static BigDecimal factor(String from, String to) {
        String a = of(from), b = of(to)
        def kind = a == b ? null : KINDS.find { it[a] && it[b] }
        return kind ? plain(kind[a].divide(kind[b])) : null
    }

    /** Without zeros at the end, and never as 3.5E+4. */
    static BigDecimal plain(BigDecimal n) { new BigDecimal(n.stripTrailingZeros().toPlainString()) }
}
