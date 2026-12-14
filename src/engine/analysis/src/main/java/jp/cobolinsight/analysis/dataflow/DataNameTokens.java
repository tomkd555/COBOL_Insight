package jp.cobolinsight.analysis.dataflow;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Data-name token scanning that DefUseAnalyzer applies to statement text. */
final class DataNameTokens {

    private DataNameTokens() {
    }

    /** Data-name token. Starts and ends with an alphanumeric character; hyphens are allowed inside. */
    static final Pattern TOKEN =
            Pattern.compile("[\\p{L}\\p{N}](?:[\\p{L}\\p{N}-]*[\\p{L}\\p{N}])?");

    static final Set<String> RESERVED = Set.of(
            // verbs / clauses
            "MOVE", "TO", "FROM", "GIVING", "BY", "INTO", "COMPUTE", "ADD", "SUBTRACT",
            "MULTIPLY", "DIVIDE", "REMAINDER", "INITIALIZE", "REPLACING", "SET", "UP", "DOWN",
            "READ", "WRITE", "REWRITE", "DELETE", "START", "OPEN", "CLOSE", "ACCEPT", "DISPLAY",
            "STRING", "UNSTRING", "DELIMITED", "DELIMITER", "POINTER", "COUNT", "TALLYING",
            "OVERFLOW", "PERFORM", "VARYING", "UNTIL", "TIMES", "THRU", "THROUGH", "AFTER",
            "BEFORE", "TEST", "CALL", "USING", "RETURNING", "GOBACK", "STOP", "RUN", "EXIT",
            "PROGRAM", "CONTINUE", "NEXT", "SENTENCE", "GO", "DEPENDING", "IF", "THEN", "ELSE",
            "EVALUATE", "WHEN", "ALSO", "INSPECT", "SEARCH", "MERGE", "SORT", "RELEASE", "RETURN",
            // scope terminators
            "END-IF", "END-EVALUATE", "END-PERFORM", "END-COMPUTE", "END-READ", "END-WRITE",
            "END-REWRITE", "END-DELETE", "END-START", "END-STRING", "END-UNSTRING", "END-CALL",
            "END-ADD", "END-SUBTRACT", "END-MULTIPLY", "END-DIVIDE", "END-SEARCH", "END-EXEC",
            "END-RECEIVE",
            // relational / logical / qualifier
            "AND", "OR", "NOT", "IS", "EQUAL", "EQUALS", "GREATER", "LESS", "THAN", "EXCEEDS",
            "OF", "IN", "ROUNDED", "CORRESPONDING", "CORR", "ON", "OFF", "SIZE", "ERROR",
            "INVALID", "KEY", "AT", "END", "NUMERIC", "ALPHABETIC", "ALPHABETIC-LOWER",
            "ALPHABETIC-UPPER", "POSITIVE", "NEGATIVE", "ADVANCING", "LINE", "LINES", "PAGE",
            "UPON", "WITH", "MODE",
            // CICS / terminal
            "EXEC", "SQL", "CICS", "RECEIVE", "SEND", "MAP", "MAPSET", "LENGTH", "RESP", "RESP2",
            "NOHANDLE", "ERASE",
            // figurative constants
            "ZERO", "ZEROS", "ZEROES", "SPACE", "SPACES", "HIGH-VALUE", "HIGH-VALUES",
            "LOW-VALUE", "LOW-VALUES", "QUOTE", "QUOTES", "NULL", "NULLS", "TRUE", "FALSE", "ALL");

    /** Variable names split into outside- and inside-parentheses. On the receiving side, outside = definition, inside (subscript / reference modification) = reference. */
    record Segment(Set<String> outside, Set<String> inside) {
    }

    static Segment split(String text) {
        StringBuilder out = new StringBuilder();
        StringBuilder in = new StringBuilder();
        int depth = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                if (depth > 0) {
                    depth--;
                }
            } else if (depth == 0) {
                out.append(c);
            } else {
                in.append(c);
            }
        }
        return new Segment(names(out.toString()), names(in.toString()));
    }

    static Set<String> names(String segment) {
        Set<String> out = new LinkedHashSet<>();
        Matcher m = TOKEN.matcher(segment);
        while (m.find()) {
            String tok = m.group();
            if (isDataName(tok)) {
                out.add(tok);
            }
        }
        return out;
    }

    static String firstDataName(String segment) {
        Matcher m = TOKEN.matcher(segment);
        while (m.find()) {
            String tok = m.group();
            if (isDataName(tok)) {
                return tok;
            }
        }
        return null;
    }

    static void addFirstName(Set<String> target, String segment) {
        String name = firstDataName(segment);
        if (name != null) {
            target.add(name);
        }
    }

    static void removeFirstName(Set<String> target, String segment) {
        String name = firstDataName(segment);
        if (name != null) {
            target.remove(name);
        }
    }

    static boolean isDataName(String tok) {
        boolean hasLetter = false;
        for (int i = 0; i < tok.length(); ) {
            int cp = tok.codePointAt(i);
            if (Character.isLetter(cp)) {
                hasLetter = true;
                break;
            }
            i += Character.charCount(cp);
        }
        return hasLetter && !RESERVED.contains(tok);
    }

    /** Blanks out string literals, uppercases, collapses whitespace to single spaces, and pads front and back with a space. */
    static String clean(String text) {
        String stripped = stripLiterals(text).toUpperCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
        return " " + stripped + " ";
    }

    /** Replaces literals with the same number of blank characters. Since the length does not change, this does not affect column-position calculations. */
    static String stripLiterals(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        char quote = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                sb.append(' ');
                if (c == quote) {
                    quote = 0;
                }
            } else if (c == '\'' || c == '"') {
                quote = c;
                sb.append(' ');
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** Position of a space-delimited keyword's start (the position of the leading space). -1 if absent. */
    static int kw(String u, String keyword) {
        return u.indexOf(" " + keyword + " ");
    }

    /** keywordStart is the position of the leading space. Returns everything from right after the keyword (after the next space) to the end. */
    static String tail(String u, int keywordStart, String keyword) {
        return u.substring(keywordStart + keyword.length() + 2);
    }

    static String cutBefore(String s, String... markers) {
        int min = s.length();
        for (String marker : markers) {
            int idx = s.indexOf(marker);
            if (idx >= 0 && idx < min) {
                min = idx;
            }
        }
        return s.substring(0, min);
    }

    @SafeVarargs
    static Set<String> union(Set<String>... sets) {
        Set<String> out = new LinkedHashSet<>();
        for (Set<String> s : sets) {
            out.addAll(s);
        }
        return out;
    }
}
