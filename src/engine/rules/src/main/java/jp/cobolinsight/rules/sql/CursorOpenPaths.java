package jp.cobolinsight.rules.sql;

import jp.cobolinsight.core.cfg.CfgNode;
import jp.cobolinsight.core.cfg.ControlFlowGraph;
import jp.cobolinsight.core.semantic.CompoundStatement;
import jp.cobolinsight.core.semantic.SimpleStatement;
import jp.cobolinsight.core.semantic.Statement;
import jp.cobolinsight.core.semantic.StatementBlock;
import jp.cobolinsight.rules.cfg.CfgSupport;
import jp.cobolinsight.rules.sql.CursorLifecycleRule.Defect;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jp.cobolinsight.core.finding.Finding;
import jp.cobolinsight.core.sql.SqlStatementKind;
import jp.cobolinsight.core.sql.SqlStatementModel;

import java.util.Map;

import static jp.cobolinsight.rules.sql.CursorOpenPaths.skipsTheOpen;
import static jp.cobolinsight.rules.sql.CursorLifecycleRule.nodesOf;

import static jp.cobolinsight.rules.sql.CursorLifecycleRule.report;

/** The paths that reach a FETCH or CLOSE of a cursor without passing its OPEN. */
final class CursorOpenPaths {

    private CursorOpenPaths() {
    }

    /** The data item a statement writes: the first name after TO, INTO or SET. */
    private static final Pattern WRITE_TARGET = Pattern.compile(
            "(?is)\\b(?:TO|INTO|SET)\\s+([\\p{L}\\p{N}$#_-]*\\p{L}[\\p{L}\\p{N}$#_-]*)");

    /**
     * Whether the paragraph holding {@code use} reaches it from its own first statement without
     * passing an OPEN of the cursor. The walk stays inside the paragraph on purpose: a PERFORM
     * node of this CFG keeps the edge to the statement after it as well as the edge into the
     * paragraph it calls, so a walk from the graph's entry can step over every PERFORM body and
     * would call almost any statement reachable with nothing executed before it. An OPEN in
     * another paragraph is therefore taken to have run, and so is an OPEN the paragraph runs on its
     * first entry alone.
     */
    static boolean skipsTheOpen(ControlFlowGraph cfg, CfgNode use, Set<CfgNode> openNodes) {
        String procedure = use.procedureName();
        if (openNodes.stream().noneMatch(open -> open.procedureName().equals(procedure))
                || opensOnFirstEntry(cfg, openNodes, procedure)) {
            return false;
        }
        CfgNode start = cfg.nodes().stream()
                .filter(node -> node.procedureName().equals(procedure)).findFirst().orElse(null);
        if (start == null || openNodes.contains(start)) {
            return false;
        }
        if (start == use) {
            return true;
        }
        return CfgSupport.forwardHasMatch(cfg, start,
                node -> openNodes.contains(node) || !node.procedureName().equals(procedure),
                node -> node == use);
    }

    /**
     * Whether an OPEN of the paragraph stands under a first-time flag: a branch whose condition
     * tests a data item that the same branch writes. The paragraph then opens the cursor on its
     * first entry and walks around the OPEN on every later one, which is the "open once, perform
     * the read paragraph until the rows run out" idiom rather than a path that fetches a cursor
     * nothing opened.
     */
    private static boolean opensOnFirstEntry(ControlFlowGraph cfg, Set<CfgNode> openNodes,
            String procedure) {
        Set<Statement> opens = Collections.newSetFromMap(new IdentityHashMap<>());
        for (CfgNode open : openNodes) {
            open.statement().ifPresent(opens::add);
        }
        for (CfgNode node : cfg.nodes()) {
            if (!node.procedureName().equals(procedure)
                    || !(node.statement().orElse(null) instanceof CompoundStatement branch)) {
                continue;
            }
            for (StatementBlock block : branch.blocks()) {
                if (holdsOneOf(block.statements(), opens)
                        && writesAnItemOf(block.statements(), branch.conditionText())) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Whether one of the statements, or one nested in them, is among {@code wanted}. */
    private static boolean holdsOneOf(List<Statement> statements, Set<Statement> wanted) {
        for (Statement statement : statements) {
            if (wanted.contains(statement)) {
                return true;
            }
            if (statement instanceof CompoundStatement compound && compound.blocks().stream()
                    .anyMatch(block -> holdsOneOf(block.statements(), wanted))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether one of the statements gives a value to a data item the condition tests. What a
     * statement writes is taken to be the first name after TO, INTO or SET, which is the target of
     * the {@code MOVE 'N' TO WS-初回} the idiom turns the flag off with; the model carries the
     * statement as text, so the name is read off that rather than from a data-flow query this rule
     * does not ask for.
     */
    private static boolean writesAnItemOf(List<Statement> statements, String condition) {
        for (Statement statement : statements) {
            if (statement instanceof SimpleStatement simple) {
                Matcher target = WRITE_TARGET.matcher(simple.text());
                if (target.find()
                        && CfgSupport.wordPattern(target.group(1)).matcher(condition).find()) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * A FETCH or CLOSE its own paragraph reaches without passing an OPEN standing in that
     * paragraph, which is the conditional OPEN the flow can walk around.
     */
    static void noOpen(ControlFlowGraph cfg, String cursor,
            List<SqlStatementModel> opens, List<SqlStatementModel> uses,
            Map<SqlStatementModel, CfgNode> nodes, List<Finding> findings, Set<String> reported) {
        Set<CfgNode> openNodes = nodesOf(opens, nodes);
        for (SqlStatementModel use : uses) {
            CfgNode node = nodes.get(use);
            if (node == null || !skipsTheOpen(cfg, node, openNodes)) {
                continue;
            }
            String verb = use.kind() == SqlStatementKind.FETCH ? "FETCH" : "CLOSE";
            if (report(findings, reported, cursor, Defect.NO_OPEN, use,
                    cursor + " の " + verb + " に到達する経路に、そのカーソルの OPEN が"
                            + "ありません。SQLCODE -501 で失敗します。")) {
                return;
            }
        }
    }
}
