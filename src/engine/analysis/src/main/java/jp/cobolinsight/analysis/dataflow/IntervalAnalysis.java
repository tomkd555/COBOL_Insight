package jp.cobolinsight.analysis.dataflow;

import jp.cobolinsight.core.cfg.CfgNode;
import jp.cobolinsight.core.cfg.ControlFlowGraph;
import jp.cobolinsight.core.dataflow.ValueInterval;
import jp.cobolinsight.core.picture.PictureType;
import jp.cobolinsight.core.semantic.CobolSemanticModel;
import jp.cobolinsight.core.semantic.DataItem;
import jp.cobolinsight.analysis.dataflow.LoopClauses.Comparison;
import jp.cobolinsight.analysis.dataflow.LoopClauses.LoopClause;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static jp.cobolinsight.analysis.dataflow.IntervalTokens.parseLiteral;
import static jp.cobolinsight.analysis.dataflow.LoopClauses.loopClauses;
import static jp.cobolinsight.analysis.dataflow.LoopClauses.loopExitTargets;
import static jp.cobolinsight.analysis.dataflow.LoopClauses.wideningNodes;

/**
 * Interval value-range analysis that tracks each variable's integer interval
 * {@link ValueInterval} with a forward data flow. The lattice is the product of each variable's
 * interval; the join is the interval hull. The transfer function computes the interval
 * arithmetic for MOVE/SET/ADD/SUBTRACT/MULTIPLY/COMPUTE and the step of a PERFORM VARYING
 * control variable; assignments that cannot be tracked, external input, and items with unknown
 * PIC are treated as unbounded.
 *
 * <p>Since the interval lattice has infinite ascending chains, widening is applied at the join
 * point of a loop's back edge (the node a back edge terminates at) to force convergence in a
 * finite number of steps. After widening, narrowing tightens the bounds from a PERFORM UNTIL's
 * continuation condition to recover precision. The tightened state is propagated only along the
 * edge into the loop body; the loop-exit edge instead receives the state tightened by the
 * negation of the continuation condition. A branch (IF/EVALUATE) is left over-approximated
 * without any interval tightening, since the CFG has no true/false edge distinction.
 *
 * <p>A paragraph PERFORM VARYING keeps FROM/BY/UNTIL in the statement text, so the control
 * variable is tracked by stepping from its initial value. An inline PERFORM's VARYING/FROM/BY
 * clauses are not kept in conditionText — only the UNTIL condition is available — so the control
 * variable's range is tightened only from the UNTIL bound (an approximation that assumes the
 * lower end of an ascending loop is 1).
 */
final class IntervalAnalysis {

    private final Map<String, ValueInterval> picBounds = new LinkedHashMap<>();
    private final Map<String, ValueInterval> valueSeeds = new LinkedHashMap<>();
    /** Numeric items whose PICTURE has no S: they hold the magnitude of whatever is stored. */
    private final Set<String> unsignedItems = new LinkedHashSet<>();
    private final IntervalTransfer transfer = new IntervalTransfer(picBounds, unsignedItems);

    private IntervalAnalysis(CobolSemanticModel model) {
        for (DataItem item : model.dataItems()) {
            collect(item);
        }
    }

    /** Returns each node's entry interval state (variable name -> interval), indexed by CfgNode identity. */
    static Map<CfgNode, Map<String, ValueInterval>> run(ControlFlowGraph cfg,
            CobolSemanticModel model) {
        return new IntervalAnalysis(model).solve(cfg);
    }

    private void collect(DataItem item) {
        String name = item.name().toUpperCase(Locale.ROOT);
        picBound(item).ifPresent(interval -> {
            if (picBounds.putIfAbsent(name, interval) == null && interval.lo() == 0) {
                unsignedItems.add(name);
            }
        });
        valueSeed(item).ifPresent(interval -> valueSeeds.putIfAbsent(name, interval));
        for (DataItem child : item.children()) {
            collect(child);
        }
    }

    private static java.util.Optional<ValueInterval> picBound(DataItem item) {
        if (item.picture().isEmpty()) {
            return java.util.Optional.empty();
        }
        try {
            PictureType pt = PictureType.parse(item.picture().get(), item.usage().orElse(null));
            if (!pt.isNumeric()) {
                return java.util.Optional.empty();
            }
            int digits = pt.integerDigits();
            // An integer part of 19 or more digits exceeds the range representable by long, so treat it as having no bound (unbounded).
            if (digits <= 0 || digits > 18) {
                return java.util.Optional.empty();
            }
            long mag = pow10(digits) - 1;
            long lo = pt.signed() ? -mag : 0;
            return java.util.Optional.of(ValueInterval.of(lo, mag));
        } catch (RuntimeException e) {
            return java.util.Optional.empty();
        }
    }

    private static java.util.Optional<ValueInterval> valueSeed(DataItem item) {
        if (item.picture().isEmpty() || item.value().isEmpty()) {
            return java.util.Optional.empty();
        }
        try {
            PictureType pt = PictureType.parse(item.picture().get(), item.usage().orElse(null));
            if (!pt.isNumeric()) {
                return java.util.Optional.empty();
            }
        } catch (RuntimeException e) {
            return java.util.Optional.empty();
        }
        Long v = parseLiteral(item.value().get());
        return v == null ? java.util.Optional.empty() : java.util.Optional.of(ValueInterval.point(v));
    }

    private static long pow10(int n) {
        long r = 1;
        for (int i = 0; i < n; i++) {
            r *= 10;
        }
        return r;
    }

    private Map<CfgNode, Map<String, ValueInterval>> solve(ControlFlowGraph cfg) {
        Map<CfgNode, LoopClause> loopClauses = loopClauses(cfg);
        Set<CfgNode> wideningNodes = wideningNodes(cfg);
        Map<CfgNode, Set<CfgNode>> loopExits = loopExitTargets(cfg, loopClauses);

        Map<CfgNode, Map<String, ValueInterval>> flowIn = new IdentityHashMap<>();
        Map<CfgNode, Map<String, ValueInterval>> flowOut = new IdentityHashMap<>();
        // The state propagated to a loop-exit edge, held separately from flowOut which is tightened by the continuation condition.
        Map<CfgNode, Map<String, ValueInterval>> exitOut = new IdentityHashMap<>();
        for (CfgNode node : cfg.nodes()) {
            flowIn.put(node, new LinkedHashMap<>());
            flowOut.put(node, new LinkedHashMap<>());
            exitOut.put(node, new LinkedHashMap<>());
        }

        Deque<CfgNode> work = new ArrayDeque<>(cfg.nodes());
        Set<CfgNode> queued = new LinkedHashSet<>(cfg.nodes());
        long pops = 0;
        // The pop-count cap is a safeguard against runaway loops. If widening is working, each
        // node's state stabilizes in a finite number of steps, so hitting the cap means the
        // widening points were identified incorrectly.
        long cap = Math.max(200_000L, (long) cfg.nodes().size() * cfg.nodes().size());
        while (!work.isEmpty()) {
            if (++pops > cap) {
                throw new IllegalStateException("区間値域解析が収束しない(widening 不備の疑い): "
                        + cfg.programId());
            }
            CfgNode node = work.pollFirst();
            queued.remove(node);

            Map<String, ValueInterval> newIn = new LinkedHashMap<>();
            if (node == cfg.entry()) {
                newIn.putAll(valueSeeds);
            }
            for (CfgNode pred : cfg.predecessors(node)) {
                joinInto(newIn, loopExits.get(pred).contains(node)
                        ? exitOut.get(pred) : flowOut.get(pred));
            }
            flowIn.put(node, newIn);

            LoopClause clause = loopClauses.get(node);
            Map<String, ValueInterval> cand = transfer.apply(node, newIn, clause);
            if (wideningNodes.contains(node)) {
                cand = widenState(flowOut.get(node), cand);
            }
            Map<String, ValueInterval> exitCand = cand;
            if (!loopExits.get(node).isEmpty()) {
                exitCand = new LinkedHashMap<>(cand);
                narrowExit(exitCand, newIn, clause);
            }
            narrow(cand, clause);

            if (!cand.equals(flowOut.get(node)) || !exitCand.equals(exitOut.get(node))) {
                flowOut.put(node, cand);
                exitOut.put(node, exitCand);
                for (CfgNode succ : cfg.successors(node)) {
                    if (queued.add(succ)) {
                        work.addLast(succ);
                    }
                }
            }
        }
        return flowIn;
    }

    private static void joinInto(Map<String, ValueInterval> acc, Map<String, ValueInterval> other) {
        for (Map.Entry<String, ValueInterval> e : other.entrySet()) {
            acc.merge(e.getKey(), e.getValue(), Intervals::hull);
        }
    }

    private static Map<String, ValueInterval> widenState(Map<String, ValueInterval> old,
            Map<String, ValueInterval> next) {
        Map<String, ValueInterval> out = new LinkedHashMap<>();
        for (Map.Entry<String, ValueInterval> e : next.entrySet()) {
            ValueInterval ov = old.get(e.getKey());
            out.put(e.getKey(), ov == null ? e.getValue() : Intervals.widen(ov, e.getValue()));
        }
        return out;
    }

    /** Tightens the control/tested variable from a loop header's continuation condition. Applied after widening to recover precision. */
    private void narrow(Map<String, ValueInterval> state, LoopClause clause) {
        if (clause == null || clause.until() == null) {
            return;
        }
        Comparison cond = clause.until();
        if (cond.var() == null || !state.containsKey(cond.var())) {
            return;
        }
        ValueInterval bound = transfer.resolve(cond.boundToken(), state);
        ValueInterval v = state.get(cond.var());
        // The iteration stops when UNTIL becomes true, so the loop body holds under the continuation condition (the negation of UNTIL).
        switch (cond.rel()) {
            case GT -> {
                if (!bound.hiUnbounded()) {
                    state.put(cond.var(), Intervals.capHi(v, bound.hi()));
                }
            }
            case GE -> {
                if (!bound.hiUnbounded()) {
                    state.put(cond.var(), Intervals.capHi(v, bound.hi() - 1));
                }
            }
            case LT -> {
                if (!bound.loUnbounded()) {
                    state.put(cond.var(), Intervals.capLo(v, bound.lo()));
                }
            }
            case LE -> {
                if (!bound.loUnbounded()) {
                    state.put(cond.var(), Intervals.capLo(v, bound.lo() + 1));
                }
            }
            default -> {
            }
        }
    }

    /**
     * Tightens the state propagated to a loop-exit edge by the negation of the continuation
     * condition (i.e. the UNTIL condition holding). Since the iteration stops only once UNTIL
     * becomes true, the control variable after exit lies outside the bound. Propagating the
     * interval tightened for continuation as-is would make the interval narrower than it
     * actually is at a reference after exit, missing an out-of-range access.
     */
    private void narrowExit(Map<String, ValueInterval> state, Map<String, ValueInterval> in,
            LoopClause clause) {
        if (clause == null || clause.until() == null || clause.until().var() == null) {
            return;
        }
        Comparison cond = clause.until();
        ValueInterval bound = transfer.resolve(cond.boundToken(), in);
        ValueInterval v = transfer.resolve(cond.var(), in);
        switch (cond.rel()) {
            case GT -> {
                if (!bound.hiUnbounded()) {
                    state.put(cond.var(), Intervals.capLo(v, bound.hi() + 1));
                }
            }
            case GE -> {
                if (!bound.hiUnbounded()) {
                    state.put(cond.var(), Intervals.capLo(v, bound.hi()));
                }
            }
            case LT -> {
                if (!bound.loUnbounded()) {
                    state.put(cond.var(), Intervals.capHi(v, bound.lo() - 1));
                }
            }
            case LE -> {
                if (!bound.loUnbounded()) {
                    state.put(cond.var(), Intervals.capHi(v, bound.lo()));
                }
            }
            default -> {
            }
        }
    }
}
