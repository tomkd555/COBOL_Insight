package jp.cobolinsight.transpile.proc;

import jp.cobolinsight.core.semantic.CompoundStatement;
import jp.cobolinsight.core.semantic.StatementBlock;
import jp.cobolinsight.core.source.SourcePosition;
import jp.cobolinsight.core.source.SourceRange;

import java.util.ArrayList;
import java.util.List;

/** Splits statement and condition text into tokens and finds keywords among them. */
final class OperandTokens {

    private OperandTokens() {
    }

    static PExpr joinWithOp(List<PExpr> operands, String op) {
        List<PExpr> parts = new ArrayList<>();
        for (int i = 0; i < operands.size(); i++) {
            if (i > 0) {
                parts.add(new PExpr.Op(op));
            }
            parts.add(operands.get(i));
        }
        return parts.size() == 1 ? parts.get(0) : new PExpr.Arith(parts);
    }

    static int count(String s, char c) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == c) {
                n++;
            }
        }
        return n;
    }

    static SourcePosition firstThenStatementStart(CompoundStatement cs) {
        for (StatementBlock block : cs.blocks()) {
            if (block.label().equalsIgnoreCase("THEN") && !block.statements().isEmpty()) {
                return block.statements().get(0).range().start();
            }
        }
        return null;
    }

    /** From the sliced IF header, removes the leading IF and trailing THEN at word boundaries. */
    static String stripBranchKeywords(String text) {
        String result = text.trim();
        if (startsWithWord(result, "IF")) {
            result = result.substring(2).trim();
        }
        if (endsWithWord(result, "THEN")) {
            result = result.substring(0, result.length() - 4).trim();
        }
        return result;
    }

    private static boolean startsWithWord(String text, String word) {
        return text.regionMatches(true, 0, word, 0, word.length())
                && (text.length() == word.length() || !isWordChar(text.charAt(word.length())));
    }

    private static boolean endsWithWord(String text, String word) {
        int start = text.length() - word.length();
        return start >= 0 && text.regionMatches(true, start, word, 0, word.length())
                && (start == 0 || !isWordChar(text.charAt(start - 1)));
    }

    private static boolean isWordChar(char c) {
        return Character.isLetterOrDigit(c) || c == '-' || c == '_';
    }

    static RelOp mapRelOp(String tok) {
        return switch (tok) {
            case "=" -> RelOp.EQ;
            case ">" -> RelOp.GT;
            case "<" -> RelOp.LT;
            case ">=" -> RelOp.GE;
            case "<=" -> RelOp.LE;
            case "<>" -> RelOp.NE;
            default -> null;
        };
    }

    static String stripFirstWord(String text) {
        String trimmed = text.trim();
        int space = 0;
        while (space < trimmed.length() && !Character.isWhitespace(trimmed.charAt(space))) {
            space++;
        }
        return trimmed.substring(Math.min(space, trimmed.length())).trim();
    }

    /** Splits on whitespace. Whitespace inside quotes and subscript parentheses is not split. */
    static List<String> splitTokens(String text) {
        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        char quote = 0;
        int depth = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                current.append(c);
                if (c == quote) {
                    quote = 0;
                }
                continue;
            }
            if (c == '\'' || c == '"') {
                quote = c;
                current.append(c);
                continue;
            }
            if (c == '(') {
                depth++;
                current.append(c);
                continue;
            }
            if (c == ')') {
                if (depth > 0) {
                    depth--;
                }
                current.append(c);
                continue;
            }
            if (Character.isWhitespace(c) && depth == 0) {
                if (current.length() > 0) {
                    tokens.add(current.toString());
                    current.setLength(0);
                }
                continue;
            }
            current.append(c);
        }
        if (current.length() > 0) {
            tokens.add(current.toString());
        }
        return tokens;
    }

    /** Lexes a condition expression. Relational operators (= &lt; &gt; and their combinations) become independent tokens; operands and word forms become single tokens. */
    static List<String> tokenizeCondition(String text) {
        List<String> tokens = new ArrayList<>();
        int i = 0;
        int n = text.length();
        while (i < n) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (c == '=' || c == '<' || c == '>') {
                int start = i;
                while (i < n && (text.charAt(i) == '=' || text.charAt(i) == '<'
                        || text.charAt(i) == '>')) {
                    i++;
                }
                tokens.add(text.substring(start, i));
                continue;
            }
            if (c == '\'' || c == '"') {
                int start = i;
                i++;
                while (i < n && text.charAt(i) != c) {
                    i++;
                }
                if (i < n) {
                    i++;
                }
                tokens.add(text.substring(start, i));
                continue;
            }
            int start = i;
            int depth = 0;
            while (i < n) {
                char d = text.charAt(i);
                if (d == '(') {
                    depth++;
                } else if (d == ')') {
                    if (depth > 0) {
                        depth--;
                    }
                } else if (depth == 0 && (Character.isWhitespace(d) || d == '=' || d == '<'
                        || d == '>')) {
                    break;
                }
                i++;
            }
            tokens.add(text.substring(start, i));
        }
        return tokens;
    }

    static int indexOfKeyword(List<String> toks, String keyword) {
        for (int i = 0; i < toks.size(); i++) {
            if (toks.get(i).equalsIgnoreCase(keyword)) {
                return i;
            }
        }
        return -1;
    }

    static int indexOfAnyKeyword(List<String> toks, String... keywords) {
        for (int i = 0; i < toks.size(); i++) {
            for (String keyword : keywords) {
                if (toks.get(i).equalsIgnoreCase(keyword)) {
                    return i;
                }
            }
        }
        return -1;
    }

    static List<ProcStmt> one(ProcStmt stmt) {
        return List.of(stmt);
    }

    static List<ProcStmt> untranslated(String text, SourceRange range, String note) {
        List<String> lines = new ArrayList<>();
        for (String line : text.replace("\r\n", "\n").replace('\r', '\n').split("\n")) {
            lines.add(line.trim());
        }
        return List.of(new ProcStmt.Untranslated(lines, range, note));
    }
}
