package com.trading.app.service

import com.trading.app.util.UnitOfMeasure
import groovy.transform.CompileStatic
import org.springframework.stereotype.Component

import java.util.regex.Pattern

/** The official HSN and SAC codes (GST portal), kept in the app so that no internet is needed; made by scripts/hsn-list.py. It has no GST rates. */
@Component
@CompileStatic      // 22,000 rows for every letter typed
class HsnList {

    private static final Pattern GAPS = ~/[^\p{L}\d]+/, INSIDE = ~/(?<=\p{L})[-?](?=\p{L})/       // "ground-nut", and "ground?nut" as the file has it

    /** How the goods are called in the shop, and how the list calls them. */
    private static final Map<String, String> ALSO = [
        atta: "wheat flour", maida: "wheat flour", suji: "cereal groat", sooji: "cereal groat", rava: "cereal groat", besan: "flour leguminous", gehu: "wheat", gehun: "wheat", chawal: "rice", makka: "maize",
        jowar: "sorghum", bajra: "millet", dal: "dried leguminous", daal: "dried leguminous", gram: "dried leguminous", moong: "vigna dried leguminous", mung: "vigna dried leguminous", urad: "vigna dried leguminous", masoor: "lentil", masur: "lentil", chana: "chickpea",
        arhar: "pigeon", tur: "pigeon", toor: "pigeon", rajma: "kidney bean", haldi: "turmeric", jeera: "cumin", dhania: "coriander", mirch: "capsicum", mirchi: "capsicum", chilli: "capsicum", elaichi: "cardamom",
        laung: "clove", methi: "fenugreek", imli: "tamarind", adrak: "ginger", lahsun: "garlic", pyaz: "onion", aloo: "potato", kaju: "cashew", badam: "almond", kishmish: "raisin", til: "sesam", sesame: "sesam",
        sarson: "mustard", mungfali: "groundnut", moongfali: "groundnut", peanut: "groundnut", tel: "oil", chini: "cane sugar", sugar: "cane sugar", gur: "jaggery", namak: "salt", chai: "tea", doodh: "milk", dahi: "curdled", makhan: "butter",
        paneer: "cheese", sabun: "soap", toothpaste: "dentifrice", notebook: "note book",
        shoe: "footwear", sandal: "footwear", chappal: "footwear", slipper: "footwear", purse: "hand bag", chair: "seat", table: "furniture", bulb: "lamp", tv: "television", laptop: "automatic data processing", computer: "automatic data processing",
        battery: "accumulator", tyre: "pneumatic tyre", lock: "padlock", knife: "knives", lipstick: "lip make", detergent: "washing preparation", petrol: "motor spirit", tablet: "medicament", medicine: "medicament", pickle: "vegetable vinegar", achar: "vegetable vinegar", wooden: "wood",
        poha: "paws mudi", pohe: "paws mudi", chira: "paws mudi", chuda: "paws mudi", kurti: "kurta", kurta: "kurta", zip: "slide fastener", zipper: "slide fastener", kettle: "electro thermic"
    ]

    /** Two words that are another thing than each of them. */
    private static final Map<Pattern, String> TOGETHER = [
        (~/\b(?:green|black)\s+gram\b/): "moong", (~/\b(?:jowar|bajra|ragi)\s+(?:atta|flour)\b/): "cereal flour", (~/\b(makka|maize|corn|rice|chawal|chana|gram|soya)\s+atta\b/): '$1 flour', (~/\bchilli\s+sauce\b/): "sauce",
        (~/\b(?:cattle|poultry|animal)\s+feed\b/): "animal feeding", (~/\bdry\s+fruits?\b/): "fruit dried", (~/\bice\s+cream\b/): "icecream", (~/\bhair\s+oil\b/): "hair preparation", (~/\b(?:gold|silver)\s+(?:ring|chain|necklace|bangle|earring)s?\b/): "jewellery",
        (~/\b(?:washing|detergent)\s+powder\b/): "detergent", (~/\bhand\s*wash\b/): "soap", (~/\b(?:match\s*box|machis)\b/): "matches", (~/\bbed\s*sheets?\b/): "bed linen", (~/\b(?:engine|motor|gear)\s+oil\b/): "lubricating oil", (~/\belectric(?:al)?\s+wire\b/): "insulated wire",
        (~/\bwall\s+paint\b/): "paint varnish", (~/\b(?:a4|copier)\s+paper\b/): "uncoated paper writing", (~/\b(?:(?:mobile|phone|laptop|battery)\s+)?charger\b/): "static converter", (~/\b(?:sugar\s+)?cand(?:y|ies)\b/): "confectionery", (~/\bbutter\s+milk\b/): "buttermilk", (~/\btable\s+(?=fan\b|lamp\b|salt\b)/): "", (~/\b(?:dry|pencil)\s+(?:cell|battery)\b/): "primary cell"
    ]
    /** Say nothing about the goods ("Red Chilli", "Black Salt"); they only put the finer code that has them first. */
    private static final List<String> COLOUR = " red green white black yellow golden royal special super premium pure fresh loose brand new".split("(?= )").toList()
    /** Left out when the list does not have them together with the rest: the pack first ("Wheat Bag", but "Paper Bag"), then these ("Tata Tea Gold", but "Milk Powder"). */
    private static final List<String> PACK = UnitOfMeasure.SPELLINGS.findAll { !(it.value in ["MTR", "FT"]) }.collect { " " + it.key } + [" sack", " katta", " bori", " dabba"], EXTRA = [" gold", " silver", " dry", " powder"]

    private static class Code {
        String code, text, words, joined      // words: small letters, a space around each; joined: "groundnut" for "ground-nut"
        List<Code> above = []                 // 1507 and 150790 for 15079010
        int placeOf(Asked word) {
            int at = words.indexOf(word.text)
            if (at < 0) at = joined.indexOf(word.text)
            return at >= 0 && word.pack && !whole(word) ? -1 : at          // "bag" is not "bagasse"
        }
        boolean has(Asked word) {             // in its heading
            for (Code up : above) if (up.placeOf(word) >= 0) return true
            return false
        }
        boolean whole(Asked word) {
            for (String form : word.forms) if (words.contains(form) || joined.contains(form)) return true
            return false
        }
    }
    private static class Asked {          // one word, made ready once and not for each of the 22,000 rows
        final String text
        final String[] forms                  // the whole word: "bag ", "bags ", "bages "
        final boolean pack
        Asked(String word) { text = word; forms = [word + " ", word + "s ", word + "es "] as String[]; pack = PACK.contains(word) }
    }
    private static class Hit {
        Code of
        int own, all, place           // words in its own text, also in its heading, and how far behind the last of them stands
        int last, whole, colours      // the last of the words asked for that it has; how many are not only the start of a word ("bar" in "barley")
    }

    @Lazy private volatile List<Code> codes = read()

    /** Codes that begin with the digits, or the ones with most of the words in their own text or in the one of their heading. */
    List<Map<String, String>> find(String asked, int most = 40) {
        String digits = (asked ?: "").replaceAll(/[\s.]/, "")
        List<Code> found = digits ==~ /\d+/ ? codes.findAll { Code c -> c.code.startsWith(digits) } : byWords(wordsOf(asked))
        return found.take(most).collect { Code c -> [code: c.code, text: c.text, under: c.above && c.above[0].text != c.text ? c.above[0].text : ""] as Map<String, String> }
    }

    private List<Code> byWords(List<String> said) {
        List<String> goods = said.findAll { String w -> !COLOUR.contains(w) }, asked = goods ?: said, colours = said - asked
        List<Asked> wanted = asked.collect { String w -> new Asked(w) }, tints = colours.collect { String w -> new Asked(w) }
        List<Hit> hits = []
        Set<Integer> known = []       // a brand is in no code: it must not count as a word that is missing
        int best = 1
        for (Code c : codes) {
            Hit hit = new Hit(of: c)
            for (int i = 0; i < wanted.size(); i++) {
                Asked word = wanted[i]
                int at = c.placeOf(word)
                if (at >= 0) { hit.own++; hit.place = Math.max(hit.place, at); if (c.whole(word)) hit.whole++ }
                if (at >= 0 || c.has(word)) { hit.all++; hit.last = i; known << i }
            }
            if (hit.all > best) { best = hit.all; hits.clear() }
            if (hit.all == best) { hits << hit; hit.colours = tints.count { Asked w -> c.placeOf(w) >= 0 } as int }
        }
        for (List<String> idle in [PACK, EXTRA]) {
            List<String> plainer = asked - idle
            if (best < known.size() && plainer && plainer.size() < asked.size()) return byWords(plainer + colours)
        }
        // When no code has all of it, the word that is named last says what it is: "Cattle Feed", "PVC Pipe".
        // 4 digits are enough for a small trader, the finer codes follow. What the code is about stands at the start: "Salt", not "Pig fat, salted".
        return hits.toSorted { Hit a, Hit b -> b.last <=> a.last ?: b.own <=> a.own ?: b.whole <=> a.whole ?: a.of.code.length() <=> b.of.code.length() ?: b.colours <=> a.colours ?: a.place <=> b.place ?: a.of.code <=> b.of.code }.collect { Hit h -> h.of }
    }

    /** "Atta 5 Kg" -> wheat, flour, each with a space before it: sizes say nothing, and one or many is the same. */
    private static List<String> wordsOf(String text) {
        List<String> typed = TOGETHER.inject((text ?: "").toLowerCase()) { String said, Pattern two, String one -> two.matcher(said).replaceAll(one) }.split(GAPS.pattern()).toList(), words = []
        typed.eachWithIndex { String w, int i ->
            String unit = UnitOfMeasure.of(w)
            boolean weight = UnitOfMeasure.KINDS.any { it.containsKey(unit) } && !w.startsWith("gram")       // gram is a pulse too
            boolean size = unit != null && (weight || i > 0 && Character.isDigit((typed[i - 1] ?: " ").charAt(0)))
            if (w.length() < 2 || Character.isDigit(w.charAt(0)) || size) return
            String one = w.length() > 3 && w.endsWith("s") && !w.endsWith("ss") ? w.substring(0, w.length() - 1) : w
            words.addAll((ALSO[one] ?: one).split(" ").toList())
        }
        return words.unique().collect { String w -> " " + w }
    }

    private static String plain(String text) { " " + GAPS.matcher(text.toLowerCase()).replaceAll(" ") + " " }

    private static List<Code> read() {
        Map<String, Code> all = [:]
        HsnList.getResourceAsStream("/hsn-sac.tsv").eachLine("UTF-8") { String line ->
            int tab = line.indexOf("\t")
            if (tab < 0) return
            String code = line.substring(0, tab), text = line.substring(tab + 1)
            all[code] = new Code(code: code, text: text, words: plain(text), joined: plain(INSIDE.matcher(text).replaceAll("")), above: [all[code.take(4)], all[code.take(6)]].findAll { Code c -> c != null })
        }
        return all.values().toList()
    }
}
