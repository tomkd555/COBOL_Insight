package jp.cobolinsight.frontend.jcl;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.LinkedHashMap;
import java.util.Map;

import static jp.cobolinsight.frontend.jcl.Subparameters.isOneQuotedString;
import static jp.cobolinsight.frontend.jcl.Subparameters.subparameterKey;
import static jp.cobolinsight.frontend.jcl.Subparameters.subparameters;
import static jp.cobolinsight.frontend.jcl.JclParameters.unquote;

/** The subparameters of a parameter value, as an override merges them into the PROC's own. */
final class Subparameters {

    private Subparameters() {
    }

    /** Whether the whole value is one quoted string, apostrophes at both ends and none between. */
    static boolean isOneQuotedString(String value) {
        String text = value.strip();
        return text.length() >= 2 && text.startsWith("'") && text.endsWith("'")
                && text.indexOf('\'', 1) == text.length() - 1;
    }

    /** The key a subparameter is matched by: its own keyword, or the whole of it when it has none. */
    static String subparameterKey(String part) {
        String text = unquote(part.strip());
        int equals = text.indexOf('=');
        return (equals < 0 ? text : text.substring(0, equals)).toUpperCase(Locale.ROOT);
    }

    /**
     * One parameter value split on the commas that stand outside parentheses and apostrophes, with
     * the parentheses that may wrap the whole list taken off.
     */
    static List<String> subparameters(String value) {
        String text = value.strip();
        if (text.startsWith("(") && text.endsWith(")")) {
            text = text.substring(1, text.length() - 1);
        }
        List<String> parts = new ArrayList<>();
        int depth = 0;
        boolean literal = false;
        int start = 0;
        for (int at = 0; at < text.length(); at++) {
            char c = text.charAt(at);
            if (c == '\'') {
                literal = !literal;
            } else if (literal) {
                continue;
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth = Math.max(0, depth - 1);
            } else if (c == ',' && depth == 0) {
                parts.add(text.substring(start, at));
                start = at + 1;
            }
        }
        parts.add(text.substring(start));
        parts.removeIf(String::isBlank);
        return parts;
    }

    /**
     * Two subparameter lists run together: the ones the override names replace the ones of the
     * same name, the rest stay as they were, and the order is the order they were first written in.
     * A list written as one quoted string, which is how AMP is usually coded, is taken apart inside
     * its apostrophes and written back inside them.
     */
    static String mergedSubparameters(String was, String now) {
        boolean quoted = isOneQuotedString(was) || isOneQuotedString(now);
        Map<String, String> parts = new LinkedHashMap<>();
        subparameters(quoted ? unquote(was.strip()) : was)
                .forEach(part -> parts.put(subparameterKey(part), part));
        subparameters(quoted ? unquote(now.strip()) : now)
                .forEach(part -> parts.put(subparameterKey(part), part));
        String joined = String.join(",", parts.values());
        if (quoted) {
            return "'" + joined + "'";
        }
        return parts.size() > 1 || was.strip().startsWith("(") ? "(" + joined + ")" : joined;
    }
}
