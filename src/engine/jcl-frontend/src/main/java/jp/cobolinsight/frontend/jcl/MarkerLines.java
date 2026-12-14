package jp.cobolinsight.frontend.jcl;

import jp.cobolinsight.frontend.jcl.JclStatements.Statement;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import jp.cobolinsight.frontend.jcl.JclStatements.Kind;

import static jp.cobolinsight.frontend.jcl.SchedulerMarkers.FLAG_COLUMN;
import static jp.cobolinsight.frontend.jcl.SchedulerMarkers.SEQUENCE_FROM;
import static jp.cobolinsight.frontend.jcl.SchedulerMarkers.SEQUENCE_TO;

/** The lines and words a scheduler's markers stand in: data lines, sequence and flag columns, symbol names. */
final class MarkerLines {

    private MarkerLines() {
    }

    /**
     * Whether every statement long enough to reach column 73 carries digits there. One that does
     * not means the columns hold operand text, and blanking them would lose it. A comment line
     * has no vote, because a banner ruled out to column 80 says nothing about how the file was
     * filed; its own columns 73-80 are blanked all the same once the vote has passed.
     */
    static boolean sequenceNumbered(String[] lines, Set<Integer> dataLines) {
        boolean any = false;
        for (int i = 0; i < lines.length; i++) {
            String body = lines[i].endsWith("\r")
                    ? lines[i].substring(0, lines[i].length() - 1) : lines[i];
            if (dataLines.contains(i + 1) || !body.startsWith("//")
                    || body.startsWith("//*") || body.length() <= SEQUENCE_FROM) {
                continue;
            }
            String columns = body.substring(SEQUENCE_FROM, Math.min(SEQUENCE_TO, body.length()));
            if (!columns.chars().allMatch(Character::isDigit)) {
                return false;
            }
            any = true;
        }
        return any;
    }

    static String blankSequence(String body) {
        int to = Math.min(SEQUENCE_TO, body.length());
        return body.substring(0, SEQUENCE_FROM) + " ".repeat(to - SEQUENCE_FROM)
                + body.substring(to);
    }

    /**
     * The lines whose column 72 carries the continuation flag: every line of a statement but its
     * last, comment lines excepted. The operand field ends at column 71, so whatever stands in
     * column 72 there says the statement carries on and is no character of the value — a reader
     * who ran the two lines together would read the flag as text.
     */
    static Set<Integer> flagLinesOf(List<Statement> statements) {
        Set<Integer> lines = new LinkedHashSet<>();
        for (Statement statement : statements) {
            if (!statement.isJclStatement()) {
                continue;
            }
            for (int line = statement.line(); line < statement.endLine(); line++) {
                lines.add(line);
            }
        }
        return lines;
    }

    /** Column 72 blanked, which moves no other column. */
    static String blankFlag(String body) {
        return body.substring(0, FLAG_COLUMN) + " " + body.substring(FLAG_COLUMN + 1);
    }

    /**
     * Upper case outside apostrophes, which is the case JCL is read in. {@code literal} says
     * whether a quoted string was still open when the line began, so a string continued onto this
     * line keeps the case its author wrote.
     */
    static String uppercased(String body, boolean literal) {
        StringBuilder out = new StringBuilder(body.length());
        boolean open = literal;
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '\'') {
                open = !open;
            }
            out.append(open && c != '\'' ? c : Character.toUpperCase(c));
        }
        return out.toString();
    }

    /** Whether a quoted string is still open after the line. */
    static boolean literalAfter(String body, boolean literal) {
        boolean open = literal;
        for (int i = 0; i < body.length(); i++) {
            open ^= body.charAt(i) == '\'';
        }
        return open;
    }

    /** Whether the name stands in the text on its own rather than inside a longer name. */
    static boolean containsWord(String text, String name) {
        for (int at = text.indexOf(name); at >= 0; at = text.indexOf(name, at + 1)) {
            if (!isNameChar(text, at - 1) && !isNameChar(text, at + name.length())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Replaces the name where it stands on its own, and leaves every longer name alone. A stand-in
     * that opens with an ampersand is a symbolic parameter, and JCL lets one follow a name
     * character — {@code PREFIX.D&SYM} is an ordinary data set name — so only where such a
     * stand-in ends is a boundary asked for.
     */
    static String replaceWords(String text, String name, String value) {
        int at = text.indexOf(name);
        if (at < 0) {
            return text;
        }
        boolean opensOnItsOwn = !name.startsWith("&");
        StringBuilder out = new StringBuilder();
        int copied = 0;
        while (at >= 0) {
            if ((!opensOnItsOwn || !isNameChar(text, at - 1))
                    && !isNameChar(text, at + name.length())) {
                out.append(text, copied, at).append(value);
                copied = at + name.length();
                at = text.indexOf(name, copied);
            } else {
                at = text.indexOf(name, at + 1);
            }
        }
        return out.append(text, copied, text.length()).toString();
    }

    /** Whether the character at that offset may stand inside a JCL name. */
    private static boolean isNameChar(String text, int at) {
        if (at < 0 || at >= text.length()) {
            return false;
        }
        char c = text.charAt(at);
        return Character.isLetterOrDigit(c) || c == '@' || c == '#' || c == '$';
    }

    static Set<Integer> dataLinesOf(List<Statement> statements) {
        Set<Integer> lines = new LinkedHashSet<>();
        for (Statement statement : statements) {
            if (statement.kind() == Kind.DATA) {
                for (int line = statement.line(); line <= statement.endLine(); line++) {
                    lines.add(line);
                }
            }
        }
        return lines;
    }
}
