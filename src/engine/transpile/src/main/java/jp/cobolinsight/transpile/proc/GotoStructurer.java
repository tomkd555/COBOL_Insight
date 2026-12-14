package jp.cobolinsight.transpile.proc;

import jp.cobolinsight.core.cfg.CfgNode;
import jp.cobolinsight.core.cfg.CfgNodeKind;
import jp.cobolinsight.core.cfg.ControlFlowGraph;
import jp.cobolinsight.core.semantic.CompoundStatement;
import jp.cobolinsight.core.semantic.GoToStatement;
import jp.cobolinsight.core.semantic.Procedure;
import jp.cobolinsight.core.semantic.ProcedureNames;
import jp.cobolinsight.core.semantic.SimpleStatement;
import jp.cobolinsight.core.semantic.Statement;
import jp.cobolinsight.core.semantic.StatementBlock;
import jp.cobolinsight.analysis.dataflow.GotoNormalizer;
import jp.cobolinsight.transpile.proc.GotoRegions.Item;
import jp.cobolinsight.transpile.proc.GotoRegions.RegionCfg;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Maps a paragraph containing GO TO into a per-procedure partial control-flow graph, reduces it to
 * reducible form via {@link GotoNormalizer}, and then structures it into sequential / branch (if) /
 * loop (while) control. Under the paragraph = method translation, PERFORM is a call and GO TO is an
 * intra-procedure control transfer. The partial CFG therefore adds no PERFORM call/return edges
 * (avoiding spurious irreducibility from the whole-program CFG's over-approximation) — only GO TO
 * edges, fall-through edges between paragraphs, and sequential edges within a paragraph.
 *
 * <p>The analysis is confined to the region containing the target paragraph's jump destinations and
 * their fall-through targets, and reduces the reducible CFG through structural analysis based on the
 * dominator and post-dominator trees. Because a GO TO's destination paragraph is also emitted as its
 * own method, pulling it into the region duplicates it, so a single COBOL line maps to multiple
 * generated locations (1:N). When GotoNormalizer duplicates an irreducible region, the duplicate is
 * identified by originalNodeId, and the duplicate's mapping carries a note. A form that cannot be
 * structured returns null, and the caller falls back to sequential traversal (rendering the GO TO as
 * an annotated untranslated statement).
 */
final class GotoStructurer {

    private static final String DUP_NOTE = "GO TO 構造化による複製(元の段落と重複)";
    /** The note of a statement a THRU range's method holds, which its own procedure's method holds too. */
    private static final String RANGE_NOTE = "一つのメソッドに展開した THRU 範囲による複製(元の段落と重複)";

    private final List<Procedure> procedures;
    private final OperandParser parser;
    private final Function<Statement, List<ProcStmt>> leafConverter;
    private final GotoRegions regions;

    GotoStructurer(List<Procedure> procedures, OperandParser parser,
            Function<Statement, List<ProcStmt>> leafConverter) {
        this.procedures = procedures;
        this.parser = parser;
        this.leafConverter = leafConverter;
        this.regions = new GotoRegions(procedures, new ProcedureNames(procedures));
    }

    /** Whether the procedure's statement tree contains a GO TO anywhere. */
    static boolean containsGoTo(Procedure procedure) {
        for (Statement s : procedure.statements()) {
            if (containsGoTo(s)) {
                return true;
            }
        }
        return false;
    }

    static boolean containsGoTo(Statement s) {
        return switch (s) {
            case GoToStatement ignored -> true;
            case SimpleStatement ignored -> false;
            case CompoundStatement c -> {
                for (StatementBlock b : c.blocks()) {
                    for (Statement inner : b.statements()) {
                        if (containsGoTo(inner)) {
                            yield true;
                        }
                    }
                }
                yield false;
            }
        };
    }

    /** The body with start reduced to structured control. Returns null if it has no GO TO or cannot be reduced. */
    List<ProcStmt> structure(Procedure start) {
        if (!containsGoTo(start)) {
            return null;
        }
        try {
            RegionCfg region = regions.buildRegion(start);
            ControlFlowGraph normalized = GotoNormalizer.normalize(region.cfg());
            if (!GotoNormalizer.isReducible(normalized)) {
                return null;
            }
            return new Analysis(normalized, region.condJumps(), region.procedureOf(),
                    regions.indexOf(start), DUP_NOTE).run();
        } catch (Unsupported unsupported) {
            return null;
        }
    }

    /**
     * The body of one method that runs the procedures {@code from} to {@code to} the way a
     * PERFORM … THRU runs them: each falls into the next unless it leaves, a GO TO to a procedure
     * of the range goes there, and the end of {@code to} returns. Null when the range holds a GO
     * TO out of it, or a form the structuring cannot reduce.
     */
    List<ProcStmt> structureRange(int from, int to) {
        try {
            Map<Integer, List<Item>> itemsByPara = new LinkedHashMap<>();
            for (int idx = from; idx <= to; idx++) {
                List<Item> items = regions.flatten(procedures.get(idx));
                if (items == null) {
                    throw new Unsupported();
                }
                itemsByPara.put(idx, items);
            }
            int nextId = 0;
            List<CfgNode> nodes = new ArrayList<>();
            CfgNode entry = new CfgNode(nextId++, CfgNodeKind.ENTRY, null, "");
            nodes.add(entry);
            Map<Integer, List<CfgNode>> paraNodes = new LinkedHashMap<>();
            Map<CfgNode, Integer> procedureOf = new IdentityHashMap<>();
            for (int idx = from; idx <= to; idx++) {
                List<CfgNode> pn = new ArrayList<>();
                for (Item item : itemsByPara.get(idx)) {
                    CfgNode node = new CfgNode(nextId++, CfgNodeKind.STATEMENT, item.statement(),
                            procedures.get(idx).name());
                    nodes.add(node);
                    pn.add(node);
                    procedureOf.put(node, idx);
                }
                paraNodes.put(idx, pn);
            }
            CfgNode exit = new CfgNode(nextId++, CfgNodeKind.EXIT, null, "");
            nodes.add(exit);
            Map<CfgNode, List<CfgNode>> successors = new LinkedHashMap<>();
            for (CfgNode node : nodes) {
                successors.put(node, new ArrayList<>());
            }
            // The first statement of each procedure, or where control goes on past an empty one.
            Map<Integer, CfgNode> paraFirst = new LinkedHashMap<>();
            for (int idx = to; idx >= from; idx--) {
                List<CfgNode> pn = paraNodes.get(idx);
                paraFirst.put(idx, !pn.isEmpty() ? pn.get(0)
                        : idx < to ? paraFirst.get(idx + 1) : exit);
            }
            successors.get(entry).add(paraFirst.get(from));
            Set<CfgNode> condJumps = Collections.newSetFromMap(new IdentityHashMap<>());
            for (int idx = from; idx <= to; idx++) {
                List<Item> items = itemsByPara.get(idx);
                List<CfgNode> pn = paraNodes.get(idx);
                CfgNode fallThrough = idx < to ? paraFirst.get(idx + 1) : exit;
                for (int i = 0; i < items.size(); i++) {
                    Item item = items.get(i);
                    CfgNode node = pn.get(i);
                    CfgNode after = (i + 1 < items.size()) ? pn.get(i + 1) : fallThrough;
                    switch (item) {
                        case Item.Leaf leaf -> successors.get(node).add(leaf.terminal() ? exit : after);
                        case Item.Jump jump -> successors.get(node).add(
                                rangeTarget(jump.target(), from, to, paraFirst));
                        case Item.CondJump cond -> {
                            condJumps.add(node);
                            successors.get(node).add(rangeTarget(cond.target(), from, to,
                                    paraFirst));
                            successors.get(node).add(after);
                        }
                    }
                }
            }
            ControlFlowGraph cfg = new ControlFlowGraph(procedures.get(from).name(), nodes,
                    entry, exit, successors);
            ControlFlowGraph normalized = GotoNormalizer.normalize(cfg);
            if (!GotoNormalizer.isReducible(normalized)) {
                return null;
            }
            return new Analysis(normalized, condJumps, procedureOf, -1, RANGE_NOTE).run();
        } catch (Unsupported unsupported) {
            return null;
        }
    }

    /** Where a GO TO inside a range goes: a procedure of the range. A GO TO out of it leaves it. */
    private static CfgNode rangeTarget(int target, int from, int to,
            Map<Integer, CfgNode> paraFirst) {
        if (target < from || target > to) {
            throw new Unsupported();
        }
        return paraFirst.get(target);
    }

    private final class Analysis {

        private final ControlFlowGraph cfg;
        private final Set<CfgNode> condJumps;
        /** The procedure index of each node GotoNormalizer kept; a duplicate it made is absent. */
        private final Map<CfgNode, Integer> procedureOf;
        private final int startIdx;
        /** The note of a statement this method holds that another method holds too. */
        private final String copyNote;
        private final Dom dom;
        private final Dom postDom;
        private final Set<CfgNode> loopHeaders = Collections.newSetFromMap(new IdentityHashMap<>());
        private final Set<CfgNode> backEdgeSources = Collections.newSetFromMap(new IdentityHashMap<>());
        private final Map<CfgNode, Set<CfgNode>> loopBodies = new IdentityHashMap<>();
        private final Set<CfgNode> visited = Collections.newSetFromMap(new IdentityHashMap<>());

        Analysis(ControlFlowGraph cfg, Set<CfgNode> condJumps, Map<CfgNode, Integer> procedureOf,
                int startIdx, String copyNote) {
            this.cfg = cfg;
            this.condJumps = condJumps;
            this.procedureOf = procedureOf;
            this.startIdx = startIdx;
            this.copyNote = copyNote;
            this.dom = Dom.build(cfg.entry(), cfg::successors, cfg::predecessors);
            this.postDom = Dom.build(cfg.exit(), cfg::predecessors, cfg::successors);
        }

        List<ProcStmt> run() {
            for (CfgNode node : cfg.nodes()) {
                for (CfgNode succ : cfg.successors(node)) {
                    if (dom.dominates(succ, node)) {
                        backEdgeSources.add(node);
                        loopHeaders.add(succ);
                        loopBodies.computeIfAbsent(succ, h -> Collections.newSetFromMap(
                                new IdentityHashMap<>())).addAll(naturalLoop(succ, node));
                    }
                }
            }
            List<CfgNode> start = cfg.successors(cfg.entry());
            if (start.isEmpty()) {
                return List.of();
            }
            return structure(start.get(0), cfg.exit());
        }

        private List<ProcStmt> structure(CfgNode from, CfgNode stop) {
            List<ProcStmt> out = new ArrayList<>();
            CfgNode node = from;
            while (node != null && node != stop && node != cfg.exit() && !visited.contains(node)) {
                if (loopHeaders.contains(node)) {
                    LoopResult loop = buildLoop(node);
                    out.add(loop.loop());
                    node = loop.exit();
                    continue;
                }
                visited.add(node);
                if (condJumps.contains(node)) {
                    CfgNode follow = postDom.immediate(node);
                    if (follow == null) {
                        throw new Unsupported();
                    }
                    out.add(buildBranch(node, follow));
                    node = follow;
                } else {
                    out.addAll(leafProcStmts(node));
                    List<CfgNode> succ = cfg.successors(node);
                    node = succ.isEmpty() ? null : succ.get(0);
                }
            }
            return out;
        }

        private ProcStmt buildBranch(CfgNode node, CfgNode follow) {
            CompoundStatement c = (CompoundStatement) node.statement().orElseThrow();
            PCond cond = parser.parseBranchCondition(c);
            List<CfgNode> succ = cfg.successors(node);
            List<ProcStmt> thenArm = structure(succ.get(0), follow);
            List<ProcStmt> elseArm = structure(succ.get(1), follow);
            String note = branchNote("条件付き GO TO を if へ構造化", cond);
            if (thenArm.isEmpty() && !elseArm.isEmpty()) {
                ProcStmt.Arm arm = new ProcStmt.Arm(new PCond.Negate(cond), elseArm);
                return new ProcStmt.Branch(List.of(arm), List.of(), c.range(), note);
            }
            return new ProcStmt.Branch(List.of(new ProcStmt.Arm(cond, thenArm)), elseArm, c.range(),
                    note);
        }

        private LoopResult buildLoop(CfgNode header) {
            visited.add(header);
            if (!condJumps.contains(header)) {
                throw new Unsupported();
            }
            CompoundStatement c = (CompoundStatement) header.statement().orElseThrow();
            PCond cond = parser.parseBranchCondition(c);
            Set<CfgNode> body = loopBodies.getOrDefault(header, Set.of());
            List<CfgNode> succ = cfg.successors(header);
            boolean trueInLoop = body.contains(succ.get(0));
            boolean falseInLoop = body.contains(succ.get(1));
            if (trueInLoop == falseInLoop) {
                throw new Unsupported();
            }
            CfgNode inLoop = trueInLoop ? succ.get(0) : succ.get(1);
            CfgNode exit = trueInLoop ? succ.get(1) : succ.get(0);
            PCond until = trueInLoop ? new PCond.Negate(cond) : cond;
            List<ProcStmt> loopBody = structure(inLoop, header);
            String note = branchNote("後方 GO TO を while ループへ構造化", cond);
            ProcStmt loop = new ProcStmt.Loop(until, loopBody, null, null, null, c.range(), note);
            return new LoopResult(loop, exit);
        }

        private String branchNote(String base, PCond cond) {
            return cond instanceof PCond.Raw ? base + " / 条件を直訳できない" : base;
        }

        private List<ProcStmt> leafProcStmts(CfgNode node) {
            Statement s = node.statement().orElseThrow();
            if (s instanceof GoToStatement g) {
                String targets = String.join(" ", g.targets());
                String note = backEdgeSources.contains(node)
                        ? "GO TO " + targets + " を while ループ先頭への戻りへ構造化"
                        : "GO TO " + targets + " を以降の順次実行へ構造化";
                return List.of(new ProcStmt.Untranslated(List.of("GO TO " + targets), g.range(), note));
            }
            List<ProcStmt> base = leafConverter.apply(s);
            boolean inlined = node.originalNodeId().isPresent()
                    || procedureOf.getOrDefault(node, -1) != startIdx;
            if (!inlined) {
                return base;
            }
            List<ProcStmt> renoted = new ArrayList<>(base.size());
            for (ProcStmt ps : base) {
                renoted.add(reNote(ps, copyNote));
            }
            return renoted;
        }

        private Set<CfgNode> naturalLoop(CfgNode header, CfgNode backSource) {
            Set<CfgNode> body = Collections.newSetFromMap(new IdentityHashMap<>());
            body.add(header);
            Deque<CfgNode> work = new ArrayDeque<>();
            if (body.add(backSource)) {
                work.push(backSource);
            }
            while (!work.isEmpty()) {
                CfgNode x = work.pop();
                for (CfgNode pred : cfg.predecessors(x)) {
                    if (body.add(pred)) {
                        work.push(pred);
                    }
                }
            }
            return body;
        }
    }

    private record LoopResult(ProcStmt loop, CfgNode exit) {
    }

    private static ProcStmt reNote(ProcStmt ps, String extra) {
        return switch (ps) {
            case ProcStmt.Assign s -> new ProcStmt.Assign(s.target(), s.value(), s.range(),
                    combine(s.note(), extra));
            case ProcStmt.Branch s -> new ProcStmt.Branch(s.arms(), s.elseBody(), s.range(),
                    combine(s.note(), extra));
            case ProcStmt.Loop s -> new ProcStmt.Loop(s.until(), s.body(), s.varyingVar(),
                    s.varyingInit(), s.varyingStep(), s.range(), combine(s.note(), extra));
            case ProcStmt.PerformCall s -> new ProcStmt.PerformCall(s.methodName(), s.range(),
                    combine(s.note(), extra));
            case ProcStmt.PerformTimes s -> new ProcStmt.PerformTimes(s.methodNames(), s.count(),
                    s.range(), combine(s.note(), extra));
            case ProcStmt.PerformThru s -> new ProcStmt.PerformThru(s.methodNames(), s.thru(), s.range(),
                    combine(s.note(), extra));
            case ProcStmt.Display s -> new ProcStmt.Display(s.operands(), s.range(),
                    combine(s.note(), extra));
            case ProcStmt.CallProgram s -> new ProcStmt.CallProgram(s.target(), s.argDescriptors(),
                    s.range(), combine(s.note(), extra));
            case ProcStmt.Return s -> new ProcStmt.Return(s.verb(), s.range(),
                    combine(s.note(), extra));
            case ProcStmt.NoOp s -> new ProcStmt.NoOp(s.verb(), s.range(), combine(s.note(), extra));
            case ProcStmt.Untranslated s -> new ProcStmt.Untranslated(s.cobolTextLines(), s.range(),
                    combine(s.note(), extra));
            case ProcStmt.EmbeddedStub s -> new ProcStmt.EmbeddedStub(s.command(),
                    s.cobolTextLines(), s.range(), combine(s.note(), extra));
        };
    }

    private static String combine(String note, String extra) {
        return note.isEmpty() ? extra : note + " / " + extra;
    }

    private static String upper(String s) {
        return s.toUpperCase(Locale.ROOT);
    }

    /** Internal signal used to bail out on detecting a form out of scope for structuring (an unsupported nested GO TO, irreducibility, failure to post-dominate, etc.). */
    static final class Unsupported extends RuntimeException {
        Unsupported() {
            // An internal signal used solely to abort structuring; it is never logged or rethrown, so it
            // carries no message and no stack trace.
            super(null, null, false, false);
        }
    }
}
