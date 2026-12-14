package jp.cobolinsight.frontend.jcl;

import jp.cobolinsight.frontend.jcl.JclStatements.Field;

import static jp.cobolinsight.frontend.jcl.JclStatements.field;

/** The fields of a statement line: where the operand field starts, and whether the line continues the one before. */
final class StatementFields {

    private StatementFields() {
    }

    /** Whether the statement carries on: column 72 written, an open apostrophe, or a comma at the
     * end of the operand field. */
    static boolean continues(String body, Field field) {
        if (!body.startsWith("//") || body.startsWith("//*")) {
            return false;
        }
        if (body.length() >= 72 && !Character.isWhitespace(body.charAt(71))) {
            return true;
        }
        if (field.literal()) {
            return true;
        }
        return field.end() > field.start() && body.charAt(field.end() - 1) == ',';
    }

    /**
     * The operand field of one line: from where the operand begins to the first blank outside
     * apostrophes, and never past column 71, so the comment a line may carry after its operand is
     * left out. {@code first} says the line still carries the name and operation fields;
     * {@code literal} whether a quoted string was open when the line began.
     */
    static Field operandField(String body, boolean first, boolean literal) {
        String text = field(body);
        int at = Math.min(2, text.length());
        if (first) {
            at = blanks(text, word(text, at));
            at = blanks(text, word(text, at));
        } else {
            at = blanks(text, at);
        }
        int start = at;
        boolean open = literal;
        while (at < text.length()) {
            char c = text.charAt(at);
            if (c == '\'') {
                open = !open;
            } else if (!open && Character.isWhitespace(c)) {
                break;
            }
            at++;
        }
        return new Field(start, at, open);
    }

    /**
     * A continuation line: {@code //} with blanks in columns 3 to 15 and the operand starting no
     * later than column 16. A comment written between continuation lines belongs to the statement
     * it splits.
     */
    static boolean isContinuation(String body) {
        String text = field(body);
        if (text.startsWith("//*")) {
            return true;
        }
        if (!text.startsWith("//") || text.substring(2).isBlank()) {
            return false;
        }
        int operand = blanks(text, 2) - 2;
        return operand >= 1 && operand <= 13;
    }

    static int word(String text, int at) {
        while (at < text.length() && !Character.isWhitespace(text.charAt(at))) {
            at++;
        }
        return at;
    }

    static int blanks(String text, int at) {
        while (at < text.length() && Character.isWhitespace(text.charAt(at))) {
            at++;
        }
        return at;
    }
}
