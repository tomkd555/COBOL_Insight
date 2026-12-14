package jp.cobolinsight.frontend.sql;

import jp.cobolinsight.core.sql.SqlStatementKind;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.CommonTableExpressionContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.FullSelectContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.SelectIntoStatementContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.SqlStatementContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.SubSelectContext;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNode;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

import static jp.cobolinsight.frontend.sql.SqlStructureInspector.descendants;
import static jp.cobolinsight.frontend.sql.SqlStructureInspector.sourceText;
import static jp.cobolinsight.frontend.sql.SqlFactExtractor.QUERY_SHAPED;

/** Reads the parse tree of a statement: children, the nodes a query block owns, rule names and source text. */
final class ParseTrees {

    private ParseTrees() {
    }

    static boolean isToken(ParseTree node, int type) {
        return node instanceof TerminalNode terminal && terminal.getSymbol().getType() == type;
    }

    /** The first name of the given rule the statement holds, restored; null when it holds none. */
    static <T extends ParserRuleContext> String nameOf(SqlStatementContext statement,
            MangledSql mangled, Class<T> type) {
        List<T> names = descendants(statement, type);
        return names.isEmpty() ? null : mangled.restore(names.get(0).getText());
    }

    static List<String> restoreAll(List<? extends ParserRuleContext> nodes,
            MangledSql mangled) {
        List<String> names = new ArrayList<>(nodes.size());
        for (ParserRuleContext node : nodes) {
            names.add(mangled.restore(node.getText()));
        }
        return names;
    }

    static List<String> distinct(List<String> names) {
        return List.copyOf(new LinkedHashSet<>(names));
    }

    /** The source text of a node with the layout kept and the mangled names put back. */
    static String excerpt(ParserRuleContext context, MangledSql mangled) {
        return mangled.restore(sourceText(context)).trim();
    }

    /** The alternative a rule matched: its first child that is a rule of its own. */
    static ParserRuleContext alternativeOf(ParserRuleContext context) {
        if (context == null) {
            return null;
        }
        for (int i = 0; i < context.getChildCount(); i++) {
            if (context.getChild(i) instanceof ParserRuleContext child) {
                return child;
            }
        }
        return null;
    }

    static String ruleNameOf(ParserRuleContext context) {
        return DB2zSQLParser.ruleNames[context.getRuleIndex()];
    }

    /**
     * The query block the statement is itself: the first one that is not a common table
     * expression's. Only a query-shaped statement has one — the first block an UPDATE or a DELETE
     * holds is the subquery of its SET or its WHERE, and that block is nobody's select list.
     */
    static ParserRuleContext ownQueryBlock(SqlStatementContext statement,
            SqlStatementKind kind) {
        return QUERY_SHAPED.contains(kind) ? firstOwn(statement, true) : null;
    }

    /** The full select the statement is itself, which is where a cursor's ORDER BY hangs. */
    static FullSelectContext ownFullSelect(SqlStatementContext statement,
            SqlStatementKind kind) {
        return QUERY_SHAPED.contains(kind)
                ? (FullSelectContext) firstOwn(statement, false) : null;
    }

    /** The first query block, or the first full select, that no common table expression owns. */
    private static ParserRuleContext firstOwn(ParseTree node, boolean wantBlock) {
        if (node instanceof CommonTableExpressionContext) {
            return null;
        }
        if (wantBlock
                ? node instanceof SubSelectContext || node instanceof SelectIntoStatementContext
                : node instanceof FullSelectContext) {
            return (ParserRuleContext) node;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            ParserRuleContext found = firstOwn(node.getChild(i), wantBlock);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    /** Every descendant of the given rule type that no nested query block owns. */
    static <T extends ParserRuleContext> List<T> own(ParserRuleContext root, Class<T> type) {
        List<T> found = new ArrayList<>();
        for (int i = 0; i < root.getChildCount(); i++) {
            collectOwn(root.getChild(i), type, found);
        }
        return found;
    }

    private static <T extends ParserRuleContext> void collectOwn(ParseTree node, Class<T> type,
            List<T> found) {
        if (node instanceof SubSelectContext || node instanceof SelectIntoStatementContext
                || node instanceof CommonTableExpressionContext) {
            return;
        }
        if (type.isInstance(node)) {
            found.add(type.cast(node));
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            collectOwn(node.getChild(i), type, found);
        }
    }

    /** The first direct child of the given rule type, or null. */
    static <T extends ParserRuleContext> T child(ParserRuleContext parent, Class<T> type) {
        List<T> found = children(parent, type);
        return found.isEmpty() ? null : found.get(0);
    }

    /** Every direct child of the given rule type, in source order. */
    static <T extends ParserRuleContext> List<T> children(ParserRuleContext parent,
            Class<T> type) {
        List<T> found = new ArrayList<>();
        for (int i = 0; i < parent.getChildCount(); i++) {
            ParseTree child = parent.getChild(i);
            if (type.isInstance(child)) {
                found.add(type.cast(child));
            }
        }
        return found;
    }
}
