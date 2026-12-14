package jp.cobolinsight.analysis.dataflow;

import jp.cobolinsight.core.cfg.CfgNode;
import jp.cobolinsight.core.cfg.CfgNodeKind;
import jp.cobolinsight.core.dataflow.ValueInterval;
import jp.cobolinsight.core.semantic.CompoundStatement;
import jp.cobolinsight.core.semantic.ControlKind;
import jp.cobolinsight.core.semantic.SimpleStatement;
import jp.cobolinsight.core.semantic.Statement;
import jp.cobolinsight.analysis.dataflow.LoopClauses.Comparison;
import jp.cobolinsight.analysis.dataflow.LoopClauses.LoopClause;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static jp.cobolinsight.analysis.dataflow.IntervalTokens.clean;
import static jp.cobolinsight.analysis.dataflow.IntervalTokens.cutBefore;
import static jp.cobolinsight.analysis.dataflow.IntervalTokens.firstOperandToken;
import static jp.cobolinsight.analysis.dataflow.IntervalTokens.isDecimalLiteral;
import static jp.cobolinsight.analysis.dataflow.IntervalTokens.kw;
import static jp.cobolinsight.analysis.dataflow.IntervalTokens.operandTokens;
import static jp.cobolinsight.analysis.dataflow.IntervalTokens.parseLiteral;
import static jp.cobolinsight.analysis.dataflow.IntervalTokens.tail;
import static jp.cobolinsight.analysis.dataflow.IntervalTokens.topLevelNames;

/** The interval transfer function of one CFG node, over the PIC bounds IntervalAnalysis collected. */
final class IntervalTransfer {

    private final Map<String, ValueInterval> picBounds;
    private final Set<String> unsignedItems;

    IntervalTransfer(Map<String, ValueInterval> picBounds, Set<String> unsignedItems) {
        this.picBounds = picBounds;
        this.unsignedItems = unsignedItems;
    }

    /**
     * The entry state of a node keeps a computed value as computed, so a rule that looks at the
     * statement after an arithmetic statement can see a result that went negative (R028). What
     * the statement itself reads is what the items hold: an unsigned item stores the magnitude.
     */
    Map<String, ValueInterval> apply(CfgNode node, Map<String, ValueInterval> entry,
            LoopClause clause) {
        Map<String, ValueInterval> in = new LinkedHashMap<>(entry);
        for (Map.Entry<String, ValueInterval> e : in.entrySet()) {
            if (unsignedItems.contains(e.getKey())) {
                e.setValue(Intervals.magnitude(e.getValue()));
            }
        }
        Map<String, ValueInterval> out = new LinkedHashMap<>(in);
        if (node.kind() != CfgNodeKind.STATEMENT) {
            return out;
        }
        Statement statement = node.statement().orElseThrow();
        if (statement instanceof CompoundStatement compound) {
            if (compound.kind() == ControlKind.LOOP) {
                inlineLoopControl(clause, in, out);
            }
            return out;
        }
        if (!(statement instanceof SimpleStatement simple)) {
            return out;
        }
        String verb = simple.verb().toUpperCase(Locale.ROOT);
        String u = clean(simple.text());
        switch (verb) {
            case "MOVE" -> move(u, in, out);
            case "SET" -> set(u, in, out);
            case "ADD" -> add(u, in, out);
            case "SUBTRACT" -> subtract(u, in, out);
            case "MULTIPLY" -> multiply(u, in, out);
            case "COMPUTE" -> compute(u, in, out);
            case "INITIALIZE" -> initialize(u, out);
            case "PERFORM" -> applyVarying(clause, in, out);
            default -> defsToUnbounded(statement, out);
        }
        return out;
    }

    void applyVarying(LoopClause clause, Map<String, ValueInterval> in,
            Map<String, ValueInterval> out) {
        if (clause == null || clause.varyingVar() == null) {
            return;
        }
        ValueInterval from = resolve(clause.fromToken(), in);
        ValueInterval by = clause.byToken() == null ? ValueInterval.point(1)
                : resolve(clause.byToken(), in);
        ValueInterval prev = in.get(clause.varyingVar());
        ValueInterval candidate = prev == null ? from
                : Intervals.hull(from, Intervals.add(prev, by));
        out.put(clause.varyingVar(), candidate);
    }

    /**
     * Tightens an inline PERFORM's control variable from its UNTIL continuation condition. The
     * parser does not keep an inline PERFORM's VARYING/FROM/BY clauses in conditionText and
     * passes only the UNTIL condition, so the initial value and step are unknown. For an
     * ascending loop (&gt;/&gt;=), the lower end is assumed to be 1, matching the common VARYING
     * idiom, and the upper end is tightened by the condition's bound.
     *
     * <p>This is not joined with the interval from before the loop is entered. The loop body
     * runs only while the continuation condition holds, so the pre-entry value (e.g. the 0 from
     * VALUE ZERO) never appears there. Joining it in would lose the assumed lower bound of 1,
     * leaving only the conclusion that the table subscript could be 0 or less.
     */
    void inlineLoopControl(LoopClause clause, Map<String, ValueInterval> in,
            Map<String, ValueInterval> out) {
        if (clause == null || clause.until() == null || clause.until().var() == null) {
            return;
        }
        Comparison cond = clause.until();
        ValueInterval bound = resolve(cond.boundToken(), in);
        Long lo;
        Long hi;
        switch (cond.rel()) {
            case GT -> {
                lo = 1L;
                hi = bound.hiUnbounded() ? null : bound.hi();
            }
            case GE -> {
                lo = 1L;
                hi = bound.hiUnbounded() ? null : bound.hi() - 1;
            }
            case LT -> {
                lo = bound.loUnbounded() ? null : bound.lo();
                hi = null;
            }
            case LE -> {
                lo = bound.loUnbounded() ? null : bound.lo() + 1;
                hi = null;
            }
            default -> {
                return;
            }
        }
        out.put(cond.var(), Intervals.make(lo, hi));
    }

    void move(String u, Map<String, ValueInterval> in, Map<String, ValueInterval> out) {
        int to = kw(u, "TO");
        if (to < 0) {
            return;
        }
        ValueInterval src = firstOperand(u.substring(0, to), in);
        for (String dst : topLevelNames(tail(u, to, "TO"))) {
            out.put(dst, src);
        }
    }

    void set(String u, Map<String, ValueInterval> in, Map<String, ValueInterval> out) {
        int up = kw(u, "UP");
        int down = kw(u, "DOWN");
        if (up >= 0 || down >= 0) {
            boolean isUp = up >= 0;
            int conn = isUp ? up : down;
            int by = kw(u, "BY");
            String amtRegion = by >= 0 ? tail(u, by, "BY") : tail(u, conn, isUp ? "UP" : "DOWN");
            ValueInterval amt = firstOperand(amtRegion, in);
            for (String name : topLevelNames(u.substring(0, conn))) {
                ValueInterval cur = resolve(name, in);
                out.put(name, isUp ? Intervals.add(cur, amt) : Intervals.sub(cur, amt));
            }
            return;
        }
        int to = kw(u, "TO");
        if (to < 0) {
            return;
        }
        ValueInterval value = firstOperand(tail(u, to, "TO"), in);
        for (String name : topLevelNames(u.substring(0, to))) {
            out.put(name, value);
        }
    }

    void add(String u, Map<String, ValueInterval> in, Map<String, ValueInterval> out) {
        String body = cutBefore(u, " ON SIZE ERROR ", " END-ADD ");
        int giving = kw(body, "GIVING");
        if (giving >= 0) {
            int to = kw(body, "TO");
            String addendRegion = to >= 0 && to < giving ? body.substring(0, to)
                    : body.substring(0, giving);
            ValueInterval sum = sumOperands(addendRegion, in);
            if (to >= 0 && to < giving) {
                sum = Intervals.add(sum, sumOperands(body.substring(to, giving), in));
            }
            for (String dst : topLevelNames(tail(body, giving, "GIVING"))) {
                out.put(dst, sum);
            }
            return;
        }
        int to = kw(body, "TO");
        if (to < 0) {
            return;
        }
        ValueInterval addends = sumOperands(body.substring(0, to), in);
        for (String dst : topLevelNames(tail(body, to, "TO"))) {
            out.put(dst, Intervals.add(resolve(dst, in), addends));
        }
    }

    void subtract(String u, Map<String, ValueInterval> in, Map<String, ValueInterval> out) {
        String body = cutBefore(u, " ON SIZE ERROR ", " END-SUBTRACT ");
        int from = kw(body, "FROM");
        if (from < 0) {
            return;
        }
        ValueInterval subtrahend = sumOperands(body.substring(0, from), in);
        int giving = kw(body, "GIVING");
        if (giving >= 0) {
            ValueInterval minuend = firstOperand(body.substring(from, giving), in);
            ValueInterval result = Intervals.sub(minuend, subtrahend);
            for (String dst : topLevelNames(tail(body, giving, "GIVING"))) {
                out.put(dst, result);
            }
            return;
        }
        for (String dst : topLevelNames(tail(body, from, "FROM"))) {
            out.put(dst, Intervals.sub(resolve(dst, in), subtrahend));
        }
    }

    void multiply(String u, Map<String, ValueInterval> in, Map<String, ValueInterval> out) {
        String body = cutBefore(u, " ON SIZE ERROR ", " END-MULTIPLY ");
        int by = kw(body, "BY");
        if (by < 0) {
            return;
        }
        ValueInterval left = firstOperand(body.substring(0, by), in);
        int giving = kw(body, "GIVING");
        if (giving >= 0) {
            ValueInterval right = firstOperand(body.substring(by, giving), in);
            ValueInterval result = Intervals.mul(left, right);
            for (String dst : topLevelNames(tail(body, giving, "GIVING"))) {
                out.put(dst, result);
            }
            return;
        }
        for (String dst : topLevelNames(tail(body, by, "BY"))) {
            out.put(dst, Intervals.mul(resolve(dst, in), left));
        }
    }

    void compute(String u, Map<String, ValueInterval> in, Map<String, ValueInterval> out) {
        String body = cutBefore(u, " ON SIZE ERROR ", " END-COMPUTE ");
        int eq = body.indexOf('=');
        if (eq < 0) {
            return;
        }
        ValueInterval value = IntervalExpr.eval(body.substring(eq + 1), tok -> resolve(tok, in));
        for (String dst : topLevelNames(body.substring(0, eq))) {
            out.put(dst, value);
        }
    }

    /** INITIALIZE fills a numeric item with 0. An item without a PIC bound cannot be determined to be numeric, so it is treated as unbounded. */
    void initialize(String u, Map<String, ValueInterval> out) {
        int replacing = kw(u, "REPLACING");
        String items = replacing >= 0 ? u.substring(0, replacing) : u;
        for (String name : topLevelNames(items)) {
            out.put(name, picBounds.containsKey(name) ? ValueInterval.point(0) : Intervals.UNBOUNDED);
        }
    }

    void defsToUnbounded(Statement statement, Map<String, ValueInterval> out) {
        for (String def : DefUseAnalyzer.extract(statement).defs()) {
            out.put(def, Intervals.UNBOUNDED);
        }
    }

    ValueInterval sumOperands(String region, Map<String, ValueInterval> state) {
        ValueInterval sum = ValueInterval.point(0);
        boolean any = false;
        for (String token : operandTokens(region)) {
            sum = Intervals.add(sum, resolve(token, state));
            any = true;
        }
        return any ? sum : Intervals.UNBOUNDED;
    }

    ValueInterval firstOperand(String region, Map<String, ValueInterval> state) {
        String token = firstOperandToken(region);
        return token == null ? Intervals.UNBOUNDED : resolve(token, state);
    }

    ValueInterval resolve(String token, Map<String, ValueInterval> state) {
        if (token == null) {
            return Intervals.UNBOUNDED;
        }
        Long literal = parseLiteral(token);
        if (literal != null) {
            return ValueInterval.point(literal);
        }
        if (isDecimalLiteral(token)) {
            // The intervals count integer digits, and a decimal literal's integer part is not
            // what its digits say, so the value is unknown to this analysis.
            return Intervals.UNBOUNDED;
        }
        String name = token.toUpperCase(Locale.ROOT);
        int paren = name.indexOf('(');
        if (paren >= 0) {
            name = name.substring(0, paren);
        }
        if (name.equals("ZERO") || name.equals("ZEROS") || name.equals("ZEROES")) {
            return ValueInterval.point(0);
        }
        ValueInterval s = state.get(name);
        if (s != null) {
            return s;
        }
        ValueInterval pb = picBounds.get(name);
        return pb != null ? pb : Intervals.UNBOUNDED;
    }
}
