package jp.cobolinsight.analysis.dataflow;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Operand and data-name token scanning that IntervalAnalysis applies to statement text. */
final class IntervalTokens {

    private IntervalTokens() {
    }

    static Long parseLiteral(String token) {
        String t = token.trim().toUpperCase(Locale.ROOT);
        if (t.equals("ZERO") || t.equals("ZEROS") || t.equals("ZEROES")) {
            return 0L;
        }
        if (!t.matches("[+-]?\\d+")) {
            return null;
        }
        try {
            return Long.parseLong(t);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** True for a numeric literal carrying a decimal point, such as ".25" or "23.50". */
    static boolean isDecimalLiteral(String token) {
        return token.trim().matches("[+-]?(?:\\d+\\.\\d+|\\.\\d+)");
    }

    static final Set<String> RESERVED = Set.of(
            // verbs
            "MOVE", "SET", "COMPUTE", "ADD", "SUBTRACT", "MULTIPLY", "DIVIDE", "INITIALIZE",
            "DISPLAY", "ACCEPT", "CALL", "READ", "WRITE", "REWRITE", "STRING", "UNSTRING",
            "PERFORM", "GOBACK", "STOP", "RUN", "EXIT", "PROGRAM", "CONTINUE",
            // clauses / conjunctions
            "ROUNDED", "CORRESPONDING", "CORR", "DEPENDING", "ON", "OFF", "SIZE", "ERROR",
            "TO", "FROM", "BY", "INTO", "GIVING", "REMAINDER", "UP", "DOWN", "THRU", "THROUGH",
            "UNTIL", "VARYING", "AFTER", "BEFORE", "TEST", "TIMES", "TALLYING", "USING",
            "RETURNING", "REPLACING", "COUNT", "OVERFLOW", "POINTER", "DELIMITED", "DELIMITER",
            "AND", "OR", "NOT", "IS", "THAN", "WITH", "OF", "IN",
            // figurative constants
            "ZERO", "ZEROS", "ZEROES", "SPACE", "SPACES", "HIGH-VALUE", "HIGH-VALUES",
            "LOW-VALUE", "LOW-VALUES", "QUOTE", "QUOTES", "GREATER", "LESS", "EQUAL");

    /** The first data-name/numeric-literal token outside parentheses. null if absent. */
    static String firstOperandToken(String region) {
        int depth = 0;
        int i = 0;
        int n = region.length();
        while (i < n) {
            char c = region.charAt(i);
            if (c == '(') {
                depth++;
                i++;
            } else if (c == ')') {
                if (depth > 0) {
                    depth--;
                }
                i++;
            } else if (depth == 0 && startsNumber(region, i)) {
                return numberToken(region, i);
            } else if (depth == 0 && Character.isLetter(c)) {
                int j = i;
                while (j < n && isNameChar(region.charAt(j))) {
                    j++;
                }
                String tok = region.substring(i, j);
                if (!RESERVED.contains(tok.toUpperCase(Locale.ROOT))) {
                    return tok;
                }
                i = j;
            } else {
                i++;
            }
        }
        return null;
    }

    /** True where a numeric literal starts, a literal written with a leading point (".25") included. */
    static boolean startsNumber(String region, int i) {
        return Character.isDigit(region.charAt(i)) || pointBeforeDigit(region, i);
    }

    /** The numeric literal starting at i, its decimal point and fraction digits included. */
    static String numberToken(String region, int i) {
        int j = i;
        boolean point = false;
        while (j < region.length()) {
            if (Character.isDigit(region.charAt(j))) {
                j++;
            } else if (!point && pointBeforeDigit(region, j)) {
                point = true;
                j++;
            } else {
                break;
            }
        }
        return region.substring(i, j);
    }

    /**
     * True for a '.' with a digit right after it. Together with digits before it, that is the
     * point of a decimal literal rather than the period that ends a sentence.
     */
    static boolean pointBeforeDigit(String region, int i) {
        return region.charAt(i) == '.' && i + 1 < region.length()
                && Character.isDigit(region.charAt(i + 1));
    }

    /** The first data name outside parentheses (numbers and reserved words are excluded). null if absent. */
    static String firstNameToken(String region) {
        int depth = 0;
        int i = 0;
        int n = region.length();
        while (i < n) {
            char c = region.charAt(i);
            if (c == '(') {
                depth++;
                i++;
            } else if (c == ')') {
                if (depth > 0) {
                    depth--;
                }
                i++;
            } else if (depth == 0 && Character.isLetter(c)) {
                int j = i;
                while (j < n && isNameChar(region.charAt(j))) {
                    j++;
                }
                String tok = region.substring(i, j);
                if (!RESERVED.contains(tok.toUpperCase(Locale.ROOT))) {
                    return tok.toUpperCase(Locale.ROOT);
                }
                i = j;
            } else {
                i++;
            }
        }
        return null;
    }

    /** Returns, in order of appearance, the data names outside parentheses (subscripts and reference modifications, reserved words, and numbers are excluded). */
    static Set<String> topLevelNames(String region) {
        Set<String> out = new LinkedHashSet<>();
        int depth = 0;
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < region.length(); i++) {
            char c = region.charAt(i);
            if (c == '(') {
                flushName(cur, out);
                depth++;
            } else if (c == ')') {
                flushName(cur, out);
                if (depth > 0) {
                    depth--;
                }
            } else if (depth == 0 && isNameChar(c)) {
                cur.append(c);
            } else {
                flushName(cur, out);
            }
        }
        flushName(cur, out);
        return out;
    }

    /** Returns, in order of appearance, the operands (data names, numeric literals) outside parentheses. */
    static List<String> operandTokens(String region) {
        List<String> out = new java.util.ArrayList<>();
        int depth = 0;
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < region.length(); i++) {
            char c = region.charAt(i);
            if (c == '(') {
                flushOperand(cur, out);
                depth++;
            } else if (c == ')') {
                flushOperand(cur, out);
                if (depth > 0) {
                    depth--;
                }
            } else if (depth == 0
                    && (isNameChar(c) || (pointBeforeDigit(region, i) && digitsOnly(cur)))) {
                cur.append(c);
            } else {
                flushOperand(cur, out);
            }
        }
        flushOperand(cur, out);
        return out;
    }

    /** True when the token built so far is a digit run, so a '.' continues it instead of ending it. */
    static boolean digitsOnly(StringBuilder cur) {
        for (int i = 0; i < cur.length(); i++) {
            if (!Character.isDigit(cur.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    static void flushName(StringBuilder cur, Set<String> out) {
        String tok = cur.toString();
        cur.setLength(0);
        if (isDataName(tok)) {
            out.add(tok.toUpperCase(Locale.ROOT));
        }
    }

    static void flushOperand(StringBuilder cur, List<String> out) {
        String tok = cur.toString();
        cur.setLength(0);
        if (tok.isEmpty()) {
            return;
        }
        if (parseLiteral(tok) != null || isDecimalLiteral(tok)) {
            out.add(tok);
        } else if (isDataName(tok)) {
            out.add(tok.toUpperCase(Locale.ROOT));
        }
    }

    static boolean isDataName(String tok) {
        if (tok.isEmpty() || RESERVED.contains(tok.toUpperCase(Locale.ROOT))) {
            return false;
        }
        boolean hasLetter = false;
        for (int i = 0; i < tok.length(); ) {
            int cp = tok.codePointAt(i);
            if (Character.isLetter(cp)) {
                hasLetter = true;
                break;
            }
            i += Character.charCount(cp);
        }
        return hasLetter;
    }

    static boolean isNameChar(char c) {
        return Character.isLetterOrDigit(c) || c == '-';
    }

    /** Blanks out string literals, uppercases, collapses whitespace to single spaces, and pads front and back with a space. */
    static String clean(String text) {
        String stripped = stripLiterals(text).toUpperCase(Locale.ROOT)
                .replaceAll("\\s+", " ").trim();
        return " " + stripped + " ";
    }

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

    static int kw(String u, String keyword) {
        return u.indexOf(" " + keyword + " ");
    }

    static String tail(String u, int keywordStart, String keyword) {
        if (keywordStart < 0) {
            return u;
        }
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
}
