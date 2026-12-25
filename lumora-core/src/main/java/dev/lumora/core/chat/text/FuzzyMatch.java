package dev.lumora.core.chat.text;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * Command completion that forgives gaps and typos: "gmc" finds "gamemodecreative", "gamemdoe" finds "gamemode",
 * "dsword" finds "minecraft:diamond_sword". Plain prefix matches always come first.
 */
public final class FuzzyMatch {
    /** Longest typed text that is matched (longer ones are no command names). */
    private static final int MAX_QUERY = 48;

    private FuzzyMatch() {
    }

    /**
     * The candidates that match {@code typed}, best first, at most {@code max}. An empty text matches everything in the
     * given order.
     */
    public static List<String> rank(String typed, Collection<String> candidates, int max) {
        List<String> unique = new ArrayList<>(new LinkedHashSet<>(candidates));
        String q = typed == null ? "" : typed.toLowerCase(Locale.ROOT);
        if (q.isEmpty()) {
            return unique.size() <= max ? unique : new ArrayList<>(unique.subList(0, max));
        }
        record Scored(String text, int score) {
        }
        List<Scored> hits = new ArrayList<>();
        for (String c : unique) {
            int s = score(q, c);
            if (s > 0) {
                hits.add(new Scored(c, s));
            }
        }
        hits.sort((a, b) -> a.score() != b.score() ? Integer.compare(b.score(), a.score())
                : a.text().length() != b.text().length() ? Integer.compare(a.text().length(), b.text().length())
                : a.text().compareTo(b.text()));
        List<String> out = new ArrayList<>();
        for (int i = 0; i < hits.size() && i < max; i++) {
            out.add(hits.get(i).text());
        }
        return out;
    }

    /** How well {@code candidate} fits the typed text; 0 = not at all. */
    public static int score(String typed, String candidate) {
        if (typed == null || candidate == null || typed.isEmpty() || typed.length() > MAX_QUERY) {
            return 0;
        }
        String q = typed.toLowerCase(Locale.ROOT);
        String c = candidate.toLowerCase(Locale.ROOT);
        int best = scorePart(q, c);
        int colon = c.indexOf(':');
        if (colon >= 0 && q.indexOf(':') < 0) {
            best = Math.max(best, scorePart(q, c.substring(colon + 1)) - 1); // the name without "minecraft:"
        }
        return Math.max(0, best);
    }

    private static int scorePart(String q, String c) {
        if (c.startsWith(q)) {
            return 1000;
        }
        int at = c.indexOf(q);
        if (at > 0) {
            return boundary(c, at) ? 900 : q.length() >= 2 ? 700 : 0;
        }
        if (q.length() < 2) {
            return 0;
        }
        int sub = subsequence(q, c);
        int typo = q.length() < 4 ? 0 : typo(q, c);
        return Math.max(sub, typo);
    }

    /** Whether a new word starts at {@code i} ("diamond_sword", "minecraft:stone"). */
    private static boolean boundary(String c, int i) {
        return i == 0 || !Character.isLetterOrDigit(c.charAt(i - 1));
    }

    /** The typed letters in order with gaps, the first one at the start of a word; more points for runs and word starts. */
    private static int subsequence(String q, String c) {
        int best = 0;
        for (int start = 0; start < c.length(); start++) {
            if (c.charAt(start) != q.charAt(0) || !boundary(c, start)) {
                continue;
            }
            int points = 0;
            int last = start;
            int qi = 1;
            for (int i = start + 1; i < c.length() && qi < q.length(); i++) {
                if (c.charAt(i) == q.charAt(qi)) {
                    points += i == last + 1 ? 12 : boundary(c, i) ? 10 : 2;
                    last = i;
                    qi++;
                }
            }
            if (qi == q.length()) {
                int gaps = last - start + 1 - q.length();
                best = Math.max(best, Math.max(1, 300 + points - gaps * 4 - start));
            }
        }
        return best;
    }

    /** One wrong, missing, extra or swapped letter against the start of the candidate (two from 8 letters on). */
    private static int typo(String q, String c) {
        int allowed = q.length() >= 8 ? 2 : 1;
        int best = Integer.MAX_VALUE;
        for (int len = Math.max(1, q.length() - allowed); len <= Math.min(c.length(), q.length() + allowed); len++) {
            best = Math.min(best, distance(q, c.substring(0, len)));
        }
        if (best > allowed) {
            return 0;
        }
        return 600 - best * 60;
    }

    /** Damerau-Levenshtein distance (swapped neighbours count once). */
    static int distance(String a, String b) {
        int[][] d = new int[a.length() + 1][b.length() + 1];
        for (int i = 0; i <= a.length(); i++) {
            d[i][0] = i;
        }
        for (int j = 0; j <= b.length(); j++) {
            d[0][j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                d[i][j] = Math.min(Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost);
                if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1)) {
                    d[i][j] = Math.min(d[i][j], d[i - 2][j - 2] + 1);
                }
            }
        }
        return d[a.length()][b.length()];
    }
}
