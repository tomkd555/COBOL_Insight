package jp.cobolinsight.frontend.sql;

import jp.cobolinsight.core.sql.SqlSetPair;
import jp.cobolinsight.core.sql.SqlStatementKind;
import jp.cobolinsight.core.sql.SqlStatementModel;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.AssignmentClauseContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.ColumnNameContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.ExpressionContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.FullSelectContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.InsertStatementContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.InsertStatementListOfValuesContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.MultipleRowInsertContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.OrderByClauseContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.SearchedDeleteContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.SearchedUpdateContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.SelectClauseContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.SelectColumnsContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.SqlStatementContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.SubSelectContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.ValuesList1Context;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.ValuesList2Context;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.WhereClauseContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.WhereCurrentOfPhraseContext;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.ParseTree;

import java.util.ArrayList;
import java.util.List;

import static jp.cobolinsight.frontend.sql.SqlStructureInspector.descendants;
import static jp.cobolinsight.frontend.sql.ParseTrees.alternativeOf;
import static jp.cobolinsight.frontend.sql.ParseTrees.child;
import static jp.cobolinsight.frontend.sql.ParseTrees.children;
import static jp.cobolinsight.frontend.sql.ParseTrees.excerpt;
import static jp.cobolinsight.frontend.sql.ParseTrees.isToken;

/** The shape of a statement's rows and clauses: the select list, WHERE and ORDER BY, SET pairs and INSERT rows. */
final class RowShapes {

    private RowShapes() {
    }

    /**
     * The items of the statement's own select list. A set operation (UNION, EXCEPT, INTERSECT)
     * keeps the first branch, and the select list of a common table expression or of a subquery is
     * not the statement's own.
     */
    static List<String> selectList(ParserRuleContext block, MangledSql mangled) {
        SelectClauseContext select = block == null ? null : child(block, SelectClauseContext.class);
        if (select == null) {
            return List.of();
        }
        if (select.SPLAT() != null) {
            return List.of("*");
        }
        List<String> items = new ArrayList<>();
        for (SelectColumnsContext item : select.selectColumns()) {
            items.add(excerpt(item, mangled));
        }
        return items;
    }

    /**
     * Whether the statement narrows its own rows. The WHERE of a subquery belongs to that
     * subquery, so it does not count; a positioned UPDATE or DELETE narrows through its cursor;
     * and a set operation narrows when any of its own branches does, because a UNION whose second
     * branch alone carries a WHERE still reads fewer rows than the whole table.
     */
    static boolean hasWhere(SqlStatementContext statement, SqlStatementKind kind,
            ParserRuleContext block, FullSelectContext fullSelect) {
        return switch (kind) {
            case UPDATE -> ownWhere(alternativeOf(statement.updateStatement()));
            case DELETE -> ownWhere(alternativeOf(statement.deleteStatement()));
            case SELECT, SELECT_INTO, DECLARE_CURSOR, INSERT ->
                    block != null && child(block, WhereClauseContext.class) != null
                            || anyBranchNarrows(fullSelect);
            default -> false;
        };
    }

    /** Whether any top-level branch of a set operation carries a WHERE of its own. */
    private static boolean anyBranchNarrows(FullSelectContext fullSelect) {
        if (fullSelect == null) {
            return false;
        }
        for (SubSelectContext branch : fullSelect.subSelect()) {
            if (child(branch, WhereClauseContext.class) != null) {
                return true;
            }
        }
        for (FullSelectContext nested : fullSelect.fullSelect()) {
            if (anyBranchNarrows(nested)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether the statement orders its own rows. A cursor's ORDER BY hangs off the full select
     * rather than the query block, and the ORDER BY of a subquery is not the statement's.
     */
    static boolean hasOrderBy(ParserRuleContext block, FullSelectContext fullSelect) {
        return fullSelect != null && fullSelect.orderByClause() != null
                || block != null && child(block, OrderByClauseContext.class) != null;
    }

    /** The WHERE of a searched UPDATE or DELETE, or the cursor of a positioned one. */
    private static boolean ownWhere(ParserRuleContext owner) {
        if (owner instanceof SearchedUpdateContext update) {
            return update.WHERE() != null;
        }
        if (owner instanceof SearchedDeleteContext delete) {
            return delete.WHERE() != null;
        }
        return owner != null && child(owner, WhereCurrentOfPhraseContext.class) != null;
    }

    /** The assignments of an UPDATE, of a positioned UPDATE and of a MERGE UPDATE branch. */
    static List<SqlSetPair> setPairs(SqlStatementContext statement, MangledSql mangled) {
        List<SqlSetPair> pairs = new ArrayList<>();
        for (AssignmentClauseContext clause
                : descendants(statement, AssignmentClauseContext.class)) {
            List<ColumnNameContext> columns = children(clause, ColumnNameContext.class);
            List<ValuesList1Context> values = children(clause, ValuesList1Context.class);
            for (int i = 0; i < Math.min(columns.size(), values.size()); i++) {
                pairs.add(new SqlSetPair(mangled.restore(columns.get(i).getText()),
                        excerpt(values.get(i), mangled)));
            }
        }
        return pairs;
    }

    /**
     * The column list and the VALUES items of an INSERT, one value per column. An INSERT ... SELECT
     * has no values, and an INSERT of several rows records the first row only, so the two lists
     * keep lining up.
     */
    static void insert(SqlStatementModel.Builder facts, InsertStatementContext insert,
            MangledSql mangled) {
        if (insert == null) {
            return;
        }
        List<String> columns = new ArrayList<>();
        for (ColumnNameContext column : insert.columnName()) {
            columns.add(mangled.restore(column.getText()));
        }
        facts.insertColumns(columns).insertValues(firstRow(insert, mangled));
    }

    /** The first VALUES row of an INSERT, split into the value of each column. */
    private static List<String> firstRow(InsertStatementContext insert, MangledSql mangled) {
        MultipleRowInsertContext wide = insert.multipleRowInsert();
        if (wide != null) {
            return rowsOf(children(wide, ValuesList2Context.class), mangled);
        }
        List<InsertStatementListOfValuesContext> rows =
                descendants(insert, InsertStatementListOfValuesContext.class);
        if (!rows.isEmpty()) {
            return rowsOf(children(rows.get(0), ValuesList1Context.class), mangled);
        }
        List<ValuesList1Context> flat = descendants(insert, ValuesList1Context.class);
        return flat.isEmpty() ? List.of() : row(flat.get(0), mangled);
    }

    private static List<String> rowsOf(List<? extends ParserRuleContext> nodes,
            MangledSql mangled) {
        List<String> values = new ArrayList<>(nodes.size());
        for (ParserRuleContext node : nodes) {
            values.addAll(row(node, mangled));
        }
        return values;
    }

    /**
     * One VALUES row split into the value of each column. The grammar reads {@code (A, B, C)} as
     * one parenthesised expression rather than as three values, so the parentheses are opened here
     * and the row comes out one item per column, lining up with the column list.
     */
    static List<String> row(ParserRuleContext value, MangledSql mangled) {
        if (value.getChildCount() != 1
                || !(value.getChild(0) instanceof ExpressionContext outer)
                || !isParenthesisedList(outer)) {
            return List.of(excerpt(value, mangled));
        }
        List<String> items = new ArrayList<>();
        for (ExpressionContext item : children(outer, ExpressionContext.class)) {
            items.add(excerpt(item, mangled));
        }
        return items;
    }

    /**
     * Whether an expression is nothing but a parenthesised list of expressions. {@code ((A+B)*C)}
     * also starts with a parenthesis, and splitting that one would tear an expression in two.
     */
    private static boolean isParenthesisedList(ExpressionContext expression) {
        int last = expression.getChildCount() - 1;
        if (last < 2 || !isToken(expression.getChild(0), DB2zSQLParser.LPAREN)
                || !isToken(expression.getChild(last), DB2zSQLParser.RPAREN)) {
            return false;
        }
        for (int i = 1; i < last; i++) {
            ParseTree child = expression.getChild(i);
            if (!(child instanceof ExpressionContext) && !isToken(child, DB2zSQLParser.COMMA)) {
                return false;
            }
        }
        return true;
    }
}
