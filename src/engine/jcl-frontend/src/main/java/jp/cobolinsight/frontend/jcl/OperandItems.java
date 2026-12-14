package jp.cobolinsight.frontend.jcl;
import java.util.ArrayList;
import java.util.List;

import jp.cobolinsight.frontend.jcl.JclStatements.Operand;
import jp.cobolinsight.frontend.jcl.OperandItems.Item;

/** The items of an operand field and their offsets, for salvaging the parameters of a statement. */
final class OperandItems {

    private OperandItems() {
    }

    /** One {@code KEYWORD=value} item of an operand, by its offsets in the statement's text. */
    record Item(String keyword, int start, int end, int valueStart, int valueEnd) {
    }

    /**
     * The top-level {@code KEYWORD=value} items of a statement's operand. A comma inside
     * parentheses or apostrophes belongs to the value it stands in, and a parameter written
     * across a continuation is left out: nothing can be put in its place without moving a column.
     */
    static List<Item> itemsOf(String text) {
        Operand operand = JclStatements.operandOf(text);
        String written = operand.text();
        int[] offsets = operand.offsets();
        List<Item> items = new ArrayList<>();
        int depth = 0;
        boolean literal = false;
        int start = 0;
        int equals = -1;
        for (int at = 0; at <= written.length(); at++) {
            // The end of the operand closes the last item whatever the depth is, because an
            // unclosed parenthesis is one of the things a statement is salvaged for.
            boolean last = at == written.length();
            char c = last ? ',' : written.charAt(at);
            if (!last && c == '\'') {
                literal = !literal;
            } else if (literal) {
                continue;
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth = Math.max(0, depth - 1);
            } else if (c == '=' && depth == 0 && equals < 0) {
                equals = at;
            } else if (c == ',' && (depth == 0 || last)) {
                Item item = item(written, offsets, start, equals, at);
                // An unclosed parenthesis that already holds a keyword of its own has swallowed
                // the parameters written after it, and where its value ends is then a guess; such
                // an item is left alone rather than salvaged along with what it swallowed.
                if (item != null && (depth == 0 || written.indexOf('=', equals + 1) < 0)) {
                    items.add(item);
                }
                start = at + 1;
                equals = -1;
            }
        }
        return items;
    }

    /** One item, or null when it carries no value or is written across a continuation. */
    static Item item(String written, int[] offsets, int start, int equals, int end) {
        if (equals <= start || equals + 1 >= end) {
            return null;
        }
        if (offsets[end - 1] - offsets[start] != end - 1 - start) {
            return null;
        }
        return new Item(written.substring(start, equals), offsets[start], offsets[end - 1] + 1,
                offsets[equals + 1], offsets[end - 1] + 1);
    }

    /** The offset in a statement's text of one line and column of it, both counted from one. */
    static int offsetOf(String text, int line, int column) {
        int at = 0;
        for (int i = 1; i < line; i++) {
            int newline = text.indexOf('\n', at);
            if (newline < 0) {
                return text.length();
            }
            at = newline + 1;
        }
        return Math.min(text.length(), at + Math.max(0, column - 1));
    }
}
