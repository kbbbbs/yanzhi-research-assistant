package com.cupk.research.documents;

import java.util.regex.Pattern;

/** Explicit author-biography syntax used by both native and GROBID source paths. */
final class ScholarlyReferenceBoundary {
    private static final Pattern BIOGRAPHY=Pattern.compile(
            "\\b\\p{Lu}[\\p{L}’'\\-]+(?:\\s+\\p{Lu}[\\p{L}’'\\-]+){1,4}"
            +"(?:\\s*\\([^)]{0,80}\\))?,?\\s+(?i:"
            +"received\\s+(?:the\\s+)?(?:[a-z.]{1,12}\\s+)?degree"
            +"|photograph\\s+and\\s+biography\\s+not\\s+available\\s+at\\s+the\\s+time\\s+of\\s+publication)");
    private ScholarlyReferenceBoundary() { }

    static int biographyStart(String text) {
        var found=BIOGRAPHY.matcher(text);
        return found.find()?found.start():-1;
    }
}
