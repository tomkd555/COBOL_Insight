package jp.cobolinsight.analysis.dataflow;

import jp.cobolinsight.core.cfg.CfgNode;
import jp.cobolinsight.core.cfg.CfgNodeKind;
import jp.cobolinsight.core.cfg.ControlFlowGraph;
import jp.cobolinsight.core.semantic.CompoundStatement;
import jp.cobolinsight.core.semantic.ControlKind;
import jp.cobolinsight.core.semantic.SimpleStatement;
import jp.cobolinsight.core.semantic.Statement;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static jp.cobolinsight.analysis.dataflow.IntervalTokens.clean;
import static jp.cobolinsight.analysis.dataflow.IntervalTokens.firstNameToken;
import static jp.cobolinsight.analysis.dataflow.IntervalTokens.firstOperandToken;
import static jp.cobolinsight.analysis.dataflow.IntervalTokens.kw;
import static jp.cobolinsight.analysis.dataflow.IntervalTokens.tail;

/** Loop control clauses and loop headers of a CFG, as IntervalAnalysis reads them. */
final class LoopClauses {

    private LoopClauses() {
    }

    /** A loop's control clauses (the VARYING step and the UNTIL continuation condition). Pre-parsed and held per header node. */
    record LoopClause(String varyingVar, String fromToken, String byToken, Comparison until) {
    }

    enum Rel {
        GT, GE, LT, LE, EQ, NE, OTHER
    }

    record Comparison(String var, Rel rel, String boundToken) {
    }

    /**
     * The exit targets for each loop header. Of the edges leaving a node that has UNTIL, one
     * that does not lead back to the node itself is treated as an exit edge; one that does lead
     * back is the loop body.
     */
    static Map<CfgNode, Set<CfgNode>> loopExitTargets(ControlFlowGraph cfg,
            Map<CfgNode, LoopClause> loopClauses) {
        Map<CfgNode, Set<CfgNode>> exits = new IdentityHashMap<>();
        for (CfgNode node : cfg.nodes()) {
            Set<CfgNode> targets = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
            LoopClause clause = loopClauses.get(node);
            if (clause != null && clause.until() != null && clause.until().var() != null) {
                for (CfgNode succ : cfg.successors(node)) {
                    if (!forwardReach(cfg, succ).contains(node)) {
                        targets.add(succ);
                    }
                }
            }
            exits.put(node, targets);
        }
        return exits;
    }

    static Map<CfgNode, LoopClause> loopClauses(ControlFlowGraph cfg) {
        Map<CfgNode, LoopClause> map = new IdentityHashMap<>();
        for (CfgNode node : cfg.nodes()) {
            if (node.kind() != CfgNodeKind.STATEMENT) {
                continue;
            }
            Statement statement = node.statement().orElseThrow();
            if (statement instanceof CompoundStatement compound
                    && compound.kind() == ControlKind.LOOP) {
                map.put(node, parseLoop(compound.conditionText(), true));
            } else if (statement instanceof SimpleStatement simple
                    && "PERFORM".equals(simple.verb().toUpperCase(Locale.ROOT))) {
                LoopClause clause = parseLoop(simple.text(), false);
                if (clause.varyingVar() != null || clause.until() != null) {
                    map.put(node, clause);
                }
            }
        }
        return map;
    }

    static LoopClause parseLoop(String text, boolean loopCompound) {
        String u = clean(text);
        int varying = kw(u, "VARYING");
        int until = kw(u, "UNTIL");
        String varyingVar = null;
        String fromToken = null;
        String byToken = null;
        if (varying >= 0) {
            String region = until >= 0 && until > varying
                    ? u.substring(varying, until) : u.substring(varying);
            varyingVar = firstNameToken(tail(region, kw(region, "VARYING"), "VARYING"));
            int from = kw(region, "FROM");
            if (from >= 0) {
                fromToken = firstOperandToken(tail(region, from, "FROM"));
            }
            int by = kw(region, "BY");
            if (by >= 0) {
                byToken = firstOperandToken(tail(region, by, "BY"));
            }
        }
        Comparison untilCond = null;
        if (until >= 0) {
            untilCond = parseComparison(tail(u, until, "UNTIL"));
        } else if (loopCompound && varying < 0) {
            untilCond = parseComparison(u);
        }
        return new LoopClause(varyingVar, fromToken, byToken, untilCond);
    }

    static Comparison parseComparison(String region) {
        int[] found = findRelation(region);
        if (found == null) {
            return null;
        }
        Rel rel = relOf(region.substring(found[0], found[1]));
        String var = firstNameToken(region.substring(0, found[0]));
        String bound = firstOperandToken(region.substring(found[1]));
        return new Comparison(var, rel, bound);
    }

    /** Returns the position [start,end) of the continuation condition's relational operator. null if absent. */
    static int[] findRelation(String region) {
        String[] worded = {" NOT = ", " NOT EQUAL ", " GREATER THAN OR EQUAL ",
                " LESS THAN OR EQUAL ", " GREATER THAN ", " LESS THAN ", " EQUAL "};
        for (String w : worded) {
            int idx = region.indexOf(w);
            if (idx >= 0) {
                return new int[] {idx, idx + w.length()};
            }
        }
        String[] symbols = {">=", "<=", ">", "<", "="};
        for (String s : symbols) {
            int idx = region.indexOf(s);
            if (idx >= 0) {
                return new int[] {idx, idx + s.length()};
            }
        }
        return null;
    }

    static Rel relOf(String op) {
        String o = op.trim();
        return switch (o) {
            case ">", "GREATER THAN" -> Rel.GT;
            case ">=", "GREATER THAN OR EQUAL" -> Rel.GE;
            case "<", "LESS THAN" -> Rel.LT;
            case "<=", "LESS THAN OR EQUAL" -> Rel.LE;
            case "=", "EQUAL" -> Rel.EQ;
            case "NOT =", "NOT EQUAL" -> Rel.NE;
            default -> Rel.OTHER;
        };
    }

    /** Treats the node a back edge terminates at (the loop header) as a widening point. Every cycle contains at least one such point. */
    static Set<CfgNode> wideningNodes(ControlFlowGraph cfg) {
        Map<CfgNode, Set<CfgNode>> reach = new IdentityHashMap<>();
        for (CfgNode node : cfg.nodes()) {
            reach.put(node, forwardReach(cfg, node));
        }
        Set<CfgNode> headers = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        for (CfgNode u : cfg.nodes()) {
            for (CfgNode v : cfg.successors(u)) {
                if (reach.get(v).contains(u)) {
                    headers.add(v);
                }
            }
        }
        return headers;
    }

    static Set<CfgNode> forwardReach(ControlFlowGraph cfg, CfgNode start) {
        Set<CfgNode> visited = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<CfgNode> queue = new ArrayDeque<>();
        queue.add(start);
        visited.add(start);
        while (!queue.isEmpty()) {
            CfgNode node = queue.removeFirst();
            for (CfgNode succ : cfg.successors(node)) {
                if (visited.add(succ)) {
                    queue.addLast(succ);
                }
            }
        }
        return visited;
    }
}
