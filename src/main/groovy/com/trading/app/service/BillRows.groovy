package com.trading.app.service

import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.text.PDFTextStripper
import org.apache.pdfbox.text.TextPosition

/** A bill as rows of words, each with its place on the page: bills put the same columns in a different order, and often with no space between them. */
class BillRows {

    static class Word {
        String text
        float x1, x2, size = 1.0f
        float getMiddle() { (x1 + x2) / 2.0f }
        boolean overlaps(Word o) { x1 < o.x2 && o.x1 < x2 }
    }

    static class Row {
        float y
        List<Word> words = []
        /** Two spaces where a column ends. */
        String getText() { words.isEmpty() ? "" : textOf(words) }
        static String textOf(List<Word> words) {
            def out = new StringBuilder(words[0].text)
            (1..<words.size()).each { i -> out << (words[i].x1 - words[i - 1].x2 > words[i].size ? "  " : " ") << words[i].text }
            return out.toString()
        }
        /** The parts of the row that stand apart from each other. */
        List<Word> getCells() {
            List<List<Word>> parts = []
            words.eachWithIndex { w, i -> if (i == 0 || w.x1 - words[i - 1].x2 > w.size) parts << [w] else parts[-1] << w }
            return parts.collect { new Word(text: it*.text.join(" "), x1: it[0].x1, x2: it[-1].x2, size: it[0].size) }
        }
    }

    /** One list of rows for each page. */
    static List<List<Row>> pages(PDDocument doc) {
        (1..doc.numberOfPages).collect { int page ->
            def glyphs = new Glyphs(startPage: page, endPage: page, sortByPosition: true, suppressDuplicateOverlappingText: true)     // bold is often the same text printed twice
            glyphs.getText(doc)
            rowsOf(glyphs.found)
        }
    }

    /** Plain text: the place of a word is the place of its first letter in the line. */
    static List<Row> ofText(List<String> lines) {
        lines.withIndex().collect { String line, int i ->
            def row = new Row(y: i * 12.0f), m = line =~ /\S+/
            while (m.find()) row.words << new Word(text: m.group(), x1: m.start() as float, x2: m.end() as float)
            row
        }
    }

    private static class Glyphs extends PDFTextStripper {
        List<TextPosition> found = []
        @Override protected void writeString(String text, List<TextPosition> positions) { found.addAll(positions.findAll { it.getDir() == 0.0f && it.getUnicode() }) }
    }

    private static List<Row> rowsOf(List<TextPosition> glyphs) {
        List<List<TextPosition>> lines = []
        glyphs.toSorted { a, b -> Float.compare(a.getYDirAdj(), b.getYDirAdj()) }.each { g ->
            if (lines && g.getYDirAdj() - lines[-1][0].getYDirAdj() <= 2.5f) lines[-1] << g else lines << [g]
        }
        return lines.collect { line -> new Row(y: line[0].getYDirAdj(), words: wordsOf(line.toSorted { a, b -> Float.compare(a.getXDirAdj(), b.getXDirAdj()) })) }.findAll { it.words }
    }

    private static List<Word> wordsOf(List<TextPosition> line) {
        List<Word> words = []
        boolean space = false
        line.each { g ->
            if (!g.getUnicode().trim()) { space = true; return }
            float size = Math.max(g.getFontSizeInPt(), g.getHeightDir()), x1 = g.getXDirAdj(), gap = words ? x1 - words[-1].x2 : 0.0f
            if (!words || gap > 0.22f * size || (space && gap > 0.1f * size)) words << new Word(text: "", x1: x1, size: size)
            words[-1].text += g.getUnicode().trim()
            words[-1].x2 = Math.max(words[-1].x2, x1 + g.getWidthDirAdj())
            space = false
        }
        return words
    }
}
