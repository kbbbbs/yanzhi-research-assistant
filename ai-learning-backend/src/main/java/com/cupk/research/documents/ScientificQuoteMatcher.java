package com.cupk.research.documents;

import java.util.ArrayList;
import java.util.List;

/** Matches layout variations while preserving a reversible UTF-16 span in the stored source. */
final class ScientificQuoteMatcher {
    record Match(String original, int start, int end, String method) { }
    private record Normalized(String text, List<Integer> starts, List<Integer> ends) { }

    private ScientificQuoteMatcher() { }

    static Match find(String source, String quote) {
        int exact = source.indexOf(quote);
        if (exact >= 0) return new Match(quote, exact, exact + quote.length(), "EXACT");
        var normalizedSource = normalize(source);
        String normalizedQuote = normalize(quote).text().strip();
        if (normalizedQuote.isEmpty()) return null;
        int offset = normalizedSource.text().indexOf(normalizedQuote);
        if (offset < 0) return null;
        int start = normalizedSource.starts().get(offset);
        int end = normalizedSource.ends().get(offset + normalizedQuote.length() - 1);
        return new Match(source.substring(start, end), start, end, "LAYOUT_NORMALIZED");
    }

    private static Normalized normalize(String source) {
        var text = new StringBuilder();
        var starts = new ArrayList<Integer>();
        var ends = new ArrayList<Integer>();
        for (int index = 0; index < source.length();) {
            int point = source.codePointAt(index);
            int end = index + Character.charCount(point);
            if ((point == '-' || point == 0x00AD) && wrappedWord(source, index, end)) {
                index = end;
                while (index < source.length() && whitespace(source.codePointAt(index)))
                    index += Character.charCount(source.codePointAt(index));
                continue;
            }
            if (whitespace(point)) {
                if (!text.isEmpty() && text.charAt(text.length() - 1) == ' ') ends.set(ends.size() - 1, end);
                else append(text, starts, ends, " ", index, end);
            } else append(text, starts, ends, ligature(point), index, end);
            index = end;
        }
        return new Normalized(text.toString(), starts, ends);
    }

    private static boolean wrappedWord(String source, int start, int end) {
        if (start == 0 || !Character.isLetter(source.codePointBefore(start))) return false;
        boolean newline = false;
        int next = end;
        while (next < source.length() && whitespace(source.codePointAt(next))) {
            int point = source.codePointAt(next);
            newline |= point == '\n' || point == '\r';
            next += Character.charCount(point);
        }
        return newline && next < source.length() && Character.isLetter(source.codePointAt(next));
    }

    private static boolean whitespace(int point) {
        return Character.isWhitespace(point) || Character.isSpaceChar(point);
    }

    private static String ligature(int point) {
        return switch (point) {
            case 0xFB00 -> "ff";
            case 0xFB01 -> "fi";
            case 0xFB02 -> "fl";
            case 0xFB03 -> "ffi";
            case 0xFB04 -> "ffl";
            case 0xFB05, 0xFB06 -> "st";
            default -> new String(Character.toChars(point));
        };
    }

    private static void append(StringBuilder text, List<Integer> starts, List<Integer> ends,
                               String value, int start, int end) {
        text.append(value);
        for (int index = 0; index < value.length(); index++) {
            starts.add(start);
            ends.add(end);
        }
    }
}
