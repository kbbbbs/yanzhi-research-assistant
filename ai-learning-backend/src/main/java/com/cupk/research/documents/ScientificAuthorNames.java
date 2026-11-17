package com.cupk.research.documents;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Shared author-year source rules. All names and offsets are literal substrings of the input. */
final class ScientificAuthorNames {
    // Keep the same author and year syntax as ScholarlyReferences metadata extraction.
    private static final Pattern YEAR = Pattern.compile("\\(((?:1[6-9]|20)\\d{2}[a-z]?)\\)");
    private static final Pattern AUTHOR_NAME = Pattern.compile("[\\p{Lu}][\\p{L}’'\\- ]{0,70},\\s*(?:\\p{Lu}\\.\\s*)+");

    record NameSpan(String text, int start, int end) { }

    private ScientificAuthorNames() { }

    static List<String> fromReference(String raw) {
        return spansFromReference(raw).stream().map(NameSpan::text).toList();
    }

    static List<NameSpan> spansFromReference(String raw) {
        var year = YEAR.matcher(raw);
        String authors = year.find() ? raw.substring(0, year.start()) : raw;
        var names = new ArrayList<NameSpan>();
        var found = AUTHOR_NAME.matcher(authors);
        while (found.find()) {
            int end = found.end();
            while (end > found.start() && Character.isWhitespace(authors.charAt(end - 1))) end--;
            names.add(new NameSpan(authors.substring(found.start(), end), found.start(), end));
        }
        return names;
    }
}
