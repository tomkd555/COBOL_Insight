package jp.cobolinsight.transpile.proc;

import jp.cobolinsight.core.semantic.CompoundStatement;
import jp.cobolinsight.core.source.SourcePosition;
import jp.cobolinsight.transpile.emit.Literals;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

import static jp.cobolinsight.transpile.proc.OperandTokens.firstThenStatementStart;
import static jp.cobolinsight.transpile.proc.OperandTokens.mapRelOp;
import static jp.cobolinsight.transpile.proc.OperandTokens.one;
import static jp.cobolinsight.transpile.proc.OperandTokens.stripBranchKeywords;
import static jp.cobolinsight.transpile.proc.OperandTokens.tokenizeCondition;

/** Parses the condition of an IF, an EVALUATE arm or a PERFORM UNTIL into a condition tree. */
final class ConditionParser {

    private final OperandParser operands;
    private final ProgramSymbols symbols;
    private final SourceSlicer slicer;

    ConditionParser(OperandParser operands, ProgramSymbols symbols, SourceSlicer slicer) {
        this.operands = operands;
        this.symbols = symbols;
        this.slicer = slicer;
    }

    /**
     * Recovers a branch (IF) condition from the original text and maps it to a condition expression.
     * The semantic model's conditionText is composed from the ranges of the condition expression's
     * syntax-tree nodes, and drops class conditions and sign conditions (e.g. NOT NUMERIC) that have
     * no node. So instead, the original text of the condition is obtained by slicing from the IF
     * header in the original source up to just before the first statement on the THEN side, and
     * stripping the IF and THEN reserved words. When the original source is not supplied, or there is
     * no statement on the THEN side, the semantic model's text is used instead.
     */
    PCond parseBranchCondition(CompoundStatement cs) {
        return parseCondition(branchConditionText(cs));
    }

    private String branchConditionText(CompoundStatement cs) {
        SourcePosition bodyStart = firstThenStatementStart(cs);
        if (slicer == null || bodyStart == null) {
            return cs.conditionText();
        }
        String text = stripBranchKeywords(slicer.between(cs.range().start(), bodyStart));
        return text.isEmpty() ? cs.conditionText() : text;
    }

    PCond parseCondition(String text) {
        List<String> toks = tokenizeCondition(text);
        if (toks.isEmpty()) {
            return new PCond.Raw(text);
        }
        CondParser parser = new CondParser(toks);
        PCond cond = parser.parseOr();
        if (cond == null || !parser.done()) {
            return new PCond.Raw(text.trim());
        }
        return cond;
    }

    private final class CondParser {
        private final List<String> toks;
        private int i;

        CondParser(List<String> toks) {
            this.toks = toks;
        }

        boolean done() {
            return i >= toks.size();
        }

        private String peek() {
            return i < toks.size() ? toks.get(i) : null;
        }

        private boolean matchKeyword(String kw) {
            if (peek() != null && peek().equalsIgnoreCase(kw)) {
                i++;
                return true;
            }
            return false;
        }

        PCond parseOr() {
            PCond left = parseAnd();
            while (left != null && matchKeyword("OR")) {
                PCond right = parseAnd();
                if (right == null) {
                    return null;
                }
                left = new PCond.Or(left, right);
            }
            return left;
        }

        PCond parseAnd() {
            PCond left = parsePrimary();
            while (left != null && matchKeyword("AND")) {
                PCond right = parsePrimary();
                if (right == null) {
                    return null;
                }
                left = new PCond.And(left, right);
            }
            return left;
        }

        PCond parsePrimary() {
            if (peek() == null) {
                return null;
            }
            String leftTok = toks.get(i++);
            String next = peek();
            boolean notFlag = false;
            if (next != null && next.equalsIgnoreCase("NOT")) {
                notFlag = true;
                i++;
                next = peek();
            }
            if (next != null && mapRelOp(next) != null) {
                RelOp op = mapRelOp(next);
                i++;
                if (peek() == null) {
                    return null;
                }
                String rightTok = toks.get(i++);
                Optional<PExpr> left = parseConditionOperand(leftTok);
                Optional<PExpr> right = parseConditionOperand(rightTok);
                if (left.isEmpty() || right.isEmpty()) {
                    return null;
                }
                RelOp effective = notFlag ? op.negate() : op;
                boolean stringCompare = ExprWriter.isString(left.get())
                        || ExprWriter.isString(right.get());
                return new PCond.Rel(left.get(), effective, right.get(), stringCompare);
            }
            if (notFlag) {
                return null;
            }
            return expandCondition(leftTok);
        }
    }

    private Optional<PExpr> parseConditionOperand(String token) {
        return operands.parseOperand(token);
    }

    private PCond expandCondition(String token) {
        Optional<ProgramSymbols.ConditionSymbol> cond = symbols.condition(token);
        if (cond.isEmpty()) {
            return null;
        }
        ProgramSymbols.ConditionSymbol symbol = cond.get();
        PExpr parent = new PExpr.Ref(symbol.parent().fieldName(), symbol.parent().isString(),
                List.of());
        boolean parentIsString = symbol.parent().isString();
        PCond combined = null;
        for (String value : symbol.values()) {
            PCond one = valueCondition(parent, parentIsString, value);
            combined = combined == null ? one : new PCond.Or(combined, one);
        }
        return combined;
    }

    private PCond valueCondition(PExpr parent, boolean parentIsString, String value) {
        int thru = Literals.indexOfThru(value);
        if (thru >= 0) {
            PExpr lo = valueLiteral(value.substring(0, thru), parentIsString);
            PExpr hi = valueLiteral(value.substring(thru + Literals.thruLength()), parentIsString);
            return new PCond.And(new PCond.Rel(parent, RelOp.GE, lo, parentIsString),
                    new PCond.Rel(parent, RelOp.LE, hi, parentIsString));
        }
        return new PCond.Rel(parent, RelOp.EQ, valueLiteral(value, parentIsString), parentIsString);
    }

    private PExpr valueLiteral(String value, boolean parentIsString) {
        String v = value.trim();
        if (Literals.isQuoted(v)) {
            return new PExpr.Lit(Literals.unquote(v), parentIsString);
        }
        String upper = v.toUpperCase(Locale.ROOT);
        if (upper.equals("ZERO") || upper.equals("ZEROS") || upper.equals("ZEROES")) {
            return new PExpr.Lit("0", false);
        }
        if (upper.equals("SPACE") || upper.equals("SPACES")) {
            return new PExpr.Lit(" ", true);
        }
        return new PExpr.Lit(v, parentIsString);
    }

    /** Builds a condition from EVALUATE's subject and WHEN value (when subject=TRUE, the WHEN clause itself is interpreted as the condition). */
    PCond evaluateArm(String subject, String whenLabel) {
        if (subject.trim().equalsIgnoreCase("TRUE")) {
            return parseCondition(whenLabel);
        }
        Optional<PExpr> left = operands.parseOperand(subject.trim());
        Optional<PExpr> right = operands.parseOperand(whenLabel.trim());
        if (left.isEmpty() || right.isEmpty()) {
            return new PCond.Raw(subject.trim() + " = " + whenLabel.trim());
        }
        boolean stringCompare = ExprWriter.isString(left.get()) || ExprWriter.isString(right.get());
        return new PCond.Rel(left.get(), RelOp.EQ, right.get(), stringCompare);
    }
}
