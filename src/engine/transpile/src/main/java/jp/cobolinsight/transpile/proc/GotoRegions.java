package jp.cobolinsight.transpile.proc;

import jp.cobolinsight.transpile.proc.GotoStructurer.Unsupported;
import jp.cobolinsight.core.cfg.CfgNode;
import jp.cobolinsight.core.cfg.CfgNodeKind;
import jp.cobolinsight.core.cfg.ControlFlowGraph;
import jp.cobolinsight.core.semantic.CompoundStatement;
import jp.cobolinsight.core.semantic.ControlKind;
import jp.cobolinsight.core.semantic.GoToStatement;
import jp.cobolinsight.core.semantic.Procedure;
import jp.cobolinsight.core.semantic.ProcedureNames;
import jp.cobolinsight.core.semantic.SimpleStatement;
import jp.cobolinsight.core.semantic.Statement;
import jp.cobolinsight.core.semantic.StatementBlock;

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
import java.util.TreeSet;

import static jp.cobolinsight.transpile.proc.GotoStructurer.containsGoTo;

/** Flattens procedures into jump items and builds the partial CFG of the region a GO TO spans. */
final class GotoRegions {

    private final List<Procedure> procedures;
    /** How a GO TO names its destination; the rule the analysis and the stored flow share. */
    private final ProcedureNames names;

    GotoRegions(List<Procedure> procedures, ProcedureNames names) {
        this.procedures = procedures;
        this.names = names;
    }

    /** The partial CFG, its IF-conditioned GO TO nodes, and the procedure index of each node. */
    record RegionCfg(ControlFlowGraph cfg, Set<CfgNode> condJumps,
            Map<CfgNode, Integer> procedureOf) {
    }

    /** One item obtained by flattening a procedure statement into a "flow element" for GO TO structuring. */
    sealed interface Item {

        Statement statement();

        /** A simple statement or a compound statement without GO TO (an opaque leaf). terminal marks a hard terminator such as STOP RUN. */
        record Leaf(Statement statement, boolean terminal) implements Item {
        }

        /** An unconditional GO TO (single destination), with the index of the destination procedure. */
        record Jump(GoToStatement statement, int target) implements Item {
        }

        /** An IF-conditioned GO TO (THEN holds only a single GO TO). true takes the jump destination, false falls through. */
        record CondJump(CompoundStatement statement, int target) implements Item {
        }
    }

    RegionCfg buildRegion(Procedure start) {
        int startIdx = indexOf(start);
        List<Integer> region = computeRegion(startIdx);

        Map<Integer, List<Item>> itemsByPara = new LinkedHashMap<>();
        for (int idx : region) {
            List<Item> items = flatten(procedures.get(idx));
            if (items == null || items.isEmpty()) {
                throw new Unsupported();
            }
            itemsByPara.put(idx, items);
        }

        int nextId = 0;
        List<CfgNode> nodes = new ArrayList<>();
        CfgNode entry = new CfgNode(nextId++, CfgNodeKind.ENTRY, null, "");
        nodes.add(entry);
        Map<Integer, CfgNode> paraFirst = new LinkedHashMap<>();
        Map<Integer, List<CfgNode>> paraNodes = new LinkedHashMap<>();
        Map<CfgNode, Integer> procedureOf = new IdentityHashMap<>();
        for (int idx : region) {
            List<CfgNode> pn = new ArrayList<>();
            for (Item item : itemsByPara.get(idx)) {
                CfgNode node = new CfgNode(nextId++, CfgNodeKind.STATEMENT, item.statement(),
                        procedures.get(idx).name());
                nodes.add(node);
                pn.add(node);
                procedureOf.put(node, idx);
            }
            paraFirst.put(idx, pn.get(0));
            paraNodes.put(idx, pn);
        }
        CfgNode exit = new CfgNode(nextId++, CfgNodeKind.EXIT, null, "");
        nodes.add(exit);

        Map<CfgNode, List<CfgNode>> successors = new LinkedHashMap<>();
        for (CfgNode node : nodes) {
            successors.put(node, new ArrayList<>());
        }
        successors.get(entry).add(paraFirst.get(startIdx));

        Set<CfgNode> condJumps = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<Integer> regionSet = new TreeSet<>(region);
        for (int idx : region) {
            List<Item> items = itemsByPara.get(idx);
            List<CfgNode> pn = paraNodes.get(idx);
            CfgNode fallThrough = fallThroughTarget(idx, startIdx, items, regionSet, paraFirst, exit);
            for (int i = 0; i < items.size(); i++) {
                Item item = items.get(i);
                CfgNode node = pn.get(i);
                CfgNode after = (i + 1 < items.size()) ? pn.get(i + 1) : fallThrough;
                switch (item) {
                    case Item.Leaf leaf -> successors.get(node).add(leaf.terminal() ? exit : after);
                    case Item.Jump jump -> successors.get(node).add(targetNode(jump.target(),
                            regionSet, paraFirst));
                    case Item.CondJump cond -> {
                        condJumps.add(node);
                        successors.get(node).add(targetNode(cond.target(), regionSet, paraFirst));
                        successors.get(node).add(after);
                    }
                }
            }
        }

        ControlFlowGraph cfg = new ControlFlowGraph(start.name(), nodes, entry, exit, successors);
        return new RegionCfg(cfg, condJumps, procedureOf);
    }

    private CfgNode targetNode(int target, Set<Integer> regionSet, Map<Integer, CfgNode> paraFirst) {
        if (!regionSet.contains(target)) {
            throw new Unsupported();
        }
        return paraFirst.get(target);
    }

    /** The position of the procedure itself in the list, a duplicate name notwithstanding. */
    int indexOf(Procedure procedure) {
        for (int i = 0; i < procedures.size(); i++) {
            if (procedures.get(i) == procedure) {
                return i;
            }
        }
        throw new Unsupported();
    }

    /** The fall-through target from the end of a paragraph. The start paragraph (invoked via PERFORM) returns at its end, so it goes to the exit. */
    private CfgNode fallThroughTarget(int idx, int startIdx, List<Item> items, Set<Integer> regionSet,
            Map<Integer, CfgNode> paraFirst, CfgNode exit) {
        if (idx == startIdx || !fallsThrough(items)) {
            return exit;
        }
        int next = idx + 1;
        return regionSet.contains(next) ? paraFirst.get(next) : exit;
    }

    private List<Integer> computeRegion(int startIdx) {
        Set<Integer> region = new TreeSet<>();
        Deque<Integer> queue = new ArrayDeque<>();
        region.add(startIdx);
        queue.add(startIdx);
        while (!queue.isEmpty()) {
            int p = queue.poll();
            List<Item> items = flatten(procedures.get(p));
            if (items == null) {
                throw new Unsupported();
            }
            for (Item item : items) {
                int target = targetOf(item);
                if (target >= 0 && region.add(target)) {
                    queue.add(target);
                }
            }
            if (p != startIdx && fallsThrough(items)) {
                int next = p + 1;
                if (next < procedures.size() && region.add(next)) {
                    queue.add(next);
                }
            }
        }
        return new ArrayList<>(region);
    }

    /** The destination of a jump, -1 for a leaf. */
    private static int targetOf(Item item) {
        return switch (item) {
            case Item.Jump jump -> jump.target();
            case Item.CondJump cond -> cond.target();
            case Item.Leaf ignored -> -1;
        };
    }

    /** Whether the paragraph falls through to the next paragraph at its end (it does not, on an unconditional GO TO, a hard terminator, or an EXIT paragraph boundary). */
    private static boolean fallsThrough(List<Item> items) {
        Item last = items.get(items.size() - 1);
        return switch (last) {
            case Item.Jump ignored -> false;
            case Item.CondJump ignored -> true;
            case Item.Leaf leaf -> !leaf.terminal() && !isPlainExit(leaf.statement());
        };
    }

    /** Flattens the procedure's statements into flow elements. Returns null if it contains a nested GO TO that is out of scope for structuring. */
    List<Item> flatten(Procedure procedure) {
        List<Item> items = new ArrayList<>();
        for (Statement s : procedure.statements()) {
            switch (s) {
                case GoToStatement g -> {
                    if (g.targets().size() != 1 || g.dependingOn().isPresent()) {
                        return null;
                    }
                    items.add(new Item.Jump(g, destination(g, procedure)));
                }
                case CompoundStatement c -> {
                    if (!containsGoTo(c)) {
                        items.add(new Item.Leaf(c, false));
                    } else {
                        GoToStatement jump = condJump(c);
                        if (jump == null) {
                            return null;
                        }
                        items.add(new Item.CondJump(c, destination(jump, procedure)));
                    }
                }
                case SimpleStatement ss -> items.add(new Item.Leaf(ss, isHardTerminator(ss)));
            }
        }
        return items;
    }

    /**
     * The index of the procedure a single-target GO TO written in {@code holder} goes to, as
     * {@link ProcedureNames} resolves it. A destination no procedure carries cannot be structured.
     */
    int destination(GoToStatement g, Procedure holder) {
        int index = names.indexOf(g.targets().get(0), g.targetSections().get(0),
                ProcedureNames.sectionOf(holder));
        if (index < 0) {
            throw new Unsupported();
        }
        return index;
    }

    /** The GO TO of an IF-conditioned GO TO form (THEN holds a single GO TO, no ELSE); otherwise null. */
    private static GoToStatement condJump(CompoundStatement c) {
        if (c.kind() != ControlKind.BRANCH || c.blocks().size() != 1) {
            return null;
        }
        StatementBlock block = c.blocks().get(0);
        if (!block.label().equalsIgnoreCase("THEN") || block.statements().size() != 1) {
            return null;
        }
        if (!(block.statements().get(0) instanceof GoToStatement g)) {
            return null;
        }
        if (g.targets().size() != 1 || g.dependingOn().isPresent()) {
            return null;
        }
        return g;
    }

    private static boolean isHardTerminator(SimpleStatement s) {
        String verb = s.verb().toUpperCase(Locale.ROOT);
        if (verb.equals("STOP") || verb.equals("GOBACK")) {
            return true;
        }
        return verb.equals("EXIT") && s.text().toUpperCase(Locale.ROOT).contains("PROGRAM");
    }

    private static boolean isPlainExit(Statement s) {
        return s instanceof SimpleStatement ss && ss.verb().equalsIgnoreCase("EXIT")
                && !ss.text().toUpperCase(Locale.ROOT).contains("PROGRAM");
    }
}
