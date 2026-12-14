package jp.cobolinsight.frontend.sql;

import jp.cobolinsight.core.sql.SqlColumnRef;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.AssignmentClauseContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.ColumnNameContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.CommonTableExpressionContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.CorrelationClauseContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.CorrelationNameContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.FromClauseContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.FunctionInvocationContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.GroupByClauseContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.HavingClauseContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.InsertOperationContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.InsertStatementContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.JoinConditionContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.LabeledDurationContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.MatchingConditionContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.MergeStatementContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.OrderByClauseContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.PositionedDeleteContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.PositionedUpdateContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.SearchConditionContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.SearchedDeleteContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.SearchedUpdateContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.SelectClauseContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.SelectIntoStatementContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.SingleTableReferenceContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.SqlStatementContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.SubSelectContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.TableNameContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.WhereClauseContext;

import org.antlr.v4.runtime.ParserRuleContext;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static jp.cobolinsight.frontend.sql.SqlStructureInspector.descendants;
import static jp.cobolinsight.frontend.sql.ParseTrees.child;
import static jp.cobolinsight.frontend.sql.ParseTrees.children;
import static jp.cobolinsight.frontend.sql.ParseTrees.own;

/** The columns a statement references, each resolved to the table its qualifier or its query block names. */
final class ColumnReferences {

    private ColumnReferences() {
    }

    /**
     * The words a built-in function takes as a keyword argument: the date and time formats, the
     * units of a labelled duration and of TIMESTAMPDIFF, and the ends TRIM works from. The grammar
     * has a rule of its own for each of these only where the function has one — TRIM, EXTRACT —
     * and reads the rest as a name inside an ordinary argument list.
     */
    private static final Set<String> KEYWORD_ARGUMENTS = Set.of(
            "ISO", "USA", "EUR", "JIS", "LOCAL",
            "YEAR", "YEARS", "MONTH", "MONTHS", "DAY", "DAYS", "HOUR", "HOURS",
            "MINUTE", "MINUTES", "SECOND", "SECONDS", "MICROSECOND", "MICROSECONDS",
            "LEADING", "TRAILING", "BOTH");

    /**
     * Every column the statement refers to, taken from the clauses that hold one: the select list,
     * the WHERE, ON and HAVING predicates, ORDER BY, GROUP BY, the SET assignments and the INSERT
     * column list. A column definition of a DECLARE TABLE and the header of a common table
     * expression declare a name rather than refer to one, so neither is here.
     *
     * <p>A qualifier is resolved through the FROM clause of the block that encloses the reference,
     * walking outwards for a correlated reference; a qualifier no block defines stays as written.</p>
     */
    static List<SqlColumnRef> columnRefs(SqlStatementContext statement, MangledSql mangled,
            Map<ParserRuleContext, Map<String, String>> correlations, List<String> cteNames) {
        Set<ColumnNameContext> columns = new LinkedHashSet<>();
        for (ParserRuleContext scope : columnScopes(statement)) {
            columns.addAll(descendants(scope, ColumnNameContext.class));
        }
        List<ColumnNameContext> ordered = new ArrayList<>(columns);
        ordered.sort(Comparator.comparingInt(column -> column.getStart().getStartIndex()));
        Set<String> ctes = new LinkedHashSet<>(cteNames);
        Map<ParserRuleContext, String> cteByBlock = new HashMap<>();
        List<SqlColumnRef> refs = new ArrayList<>();
        for (ColumnNameContext column : ordered) {
            String qualifier = qualifierOf(column, mangled);
            if (qualifier == null && isKeywordArgument(column)) {
                continue;
            }
            String table = qualifier != null
                    ? resolve(column, qualifier, mangled, correlations)
                    : ownCommonTableExpression(column, ctes, mangled, cteByBlock);
            refs.add(new SqlColumnRef(Optional.ofNullable(table),
                    mangled.restore(column.identifier1().getText())));
        }
        return refs;
    }

    /**
     * Whether an unqualified name is a built-in function's keyword argument rather than a column:
     * the date format of {@code CHAR(x, ISO)}, the unit of a labelled duration, the end TRIM works
     * from. Only inside a function call or a labelled duration, so a column really called MONTH is
     * still a column everywhere else, and a qualified {@code T.MONTH} is one even there.
     *
     * <p>ponytail: a word list, because the grammar reads the argument list of its generic scalar
     * function as plain expressions and gives these words no rule of their own. A column genuinely
     * named ISO or MONTH read inside a function is dropped with them; the upgrade is a rule per
     * function in the MAPA grammar, not a longer list here.</p>
     */
    private static boolean isKeywordArgument(ColumnNameContext column) {
        if (!KEYWORD_ARGUMENTS.contains(
                column.identifier1().getText().toUpperCase(Locale.ROOT))) {
            return false;
        }
        for (ParserRuleContext scope = column.getParent(); scope != null;
                scope = scope.getParent()) {
            if (scope instanceof FunctionInvocationContext
                    || scope instanceof LabeledDurationContext) {
                return true;
            }
        }
        return false;
    }

    /**
     * The common table expression an unqualified column belongs to: the one its own block reads,
     * when that block reads nothing else. A column a WITH clause defines is not a column of the
     * base table behind it, and a rule checking a reference against a DECLARE TABLE has to be able
     * to tell the two apart.
     */
    private static String ownCommonTableExpression(ColumnNameContext column, Set<String> ctes,
            MangledSql mangled, Map<ParserRuleContext, String> cteByBlock) {
        if (ctes.isEmpty()) {
            return null;
        }
        for (ParserRuleContext scope = column.getParent(); scope != null;
                scope = scope.getParent()) {
            if (definesCorrelations(scope)) {
                return cteByBlock.computeIfAbsent(scope,
                        block -> soleCommonTableExpressionOf(block, ctes, mangled));
            }
        }
        return null;
    }

    private static String soleCommonTableExpressionOf(ParserRuleContext block, Set<String> ctes,
            MangledSql mangled) {
        FromClauseContext from = child(block, FromClauseContext.class);
        List<TableNameContext> tables = from == null ? List.of() : own(from, TableNameContext.class);
        if (tables.size() != 1) {
            return null;
        }
        String name = mangled.restore(tables.get(0).getText());
        return ctes.contains(name) ? name : null;
    }

    /** The names the statement's WITH clause defines, in the order it defines them. */
    static List<String> cteNames(SqlStatementContext statement, MangledSql mangled) {
        List<String> names = new ArrayList<>();
        for (CommonTableExpressionContext cte
                : descendants(statement, CommonTableExpressionContext.class)) {
            TableNameContext name = child(cte, TableNameContext.class);
            if (name != null) {
                names.add(mangled.restore(name.getText()));
            }
        }
        return names;
    }

    /** The clauses a column reference may stand in. */
    private static List<ParserRuleContext> columnScopes(SqlStatementContext statement) {
        List<ParserRuleContext> scopes = new ArrayList<>();
        scopes.addAll(descendants(statement, SelectClauseContext.class));
        scopes.addAll(descendants(statement, WhereClauseContext.class));
        scopes.addAll(descendants(statement, JoinConditionContext.class));
        scopes.addAll(descendants(statement, HavingClauseContext.class));
        scopes.addAll(descendants(statement, OrderByClauseContext.class));
        scopes.addAll(descendants(statement, GroupByClauseContext.class));
        scopes.addAll(descendants(statement, AssignmentClauseContext.class));
        // A searched UPDATE or DELETE and a MERGE hold their predicate without a clause rule
        // around it, so the search condition standing under the statement itself is taken.
        List<ParserRuleContext> predicateOwners = new ArrayList<>();
        predicateOwners.addAll(descendants(statement, SearchedUpdateContext.class));
        predicateOwners.addAll(descendants(statement, SearchedDeleteContext.class));
        predicateOwners.addAll(descendants(statement, MergeStatementContext.class));
        for (ParserRuleContext owner : predicateOwners) {
            scopes.addAll(children(owner, SearchConditionContext.class));
        }
        InsertStatementContext insert = statement.insertStatement();
        if (insert != null) {
            scopes.addAll(insert.columnName());
        }
        // A MERGE holds a predicate on each WHEN and a column list on its INSERT branch.
        for (MatchingConditionContext matching
                : descendants(statement, MatchingConditionContext.class)) {
            scopes.addAll(children(matching, SearchConditionContext.class));
        }
        for (InsertOperationContext branch
                : descendants(statement, InsertOperationContext.class)) {
            scopes.addAll(branch.columnName());
        }
        return scopes;
    }

    /** The qualifier a column is written with, restored; null when the column is unqualified. */
    static String qualifierOf(ColumnNameContext column, MangledSql mangled) {
        if (column.correlationName() != null) {
            return mangled.restore(column.correlationName().getText());
        }
        return column.tableName() == null ? null : mangled.restore(column.tableName().getText());
    }

    /**
     * The table a qualifier stands for, looked up in the block that encloses the reference and
     * then in the blocks around it, so a correlation name shadowed by a nested block resolves to
     * the table that block defines.
     */
    private static String resolve(ColumnNameContext column, String qualifier, MangledSql mangled,
            Map<ParserRuleContext, Map<String, String>> correlations) {
        for (ParserRuleContext scope = column.getParent(); scope != null;
                scope = scope.getParent()) {
            if (!definesCorrelations(scope)) {
                continue;
            }
            String table = correlations
                    .computeIfAbsent(scope, block -> blockCorrelations(block, mangled))
                    .get(qualifier);
            if (table != null) {
                return table;
            }
        }
        return qualifier;
    }

    private static boolean definesCorrelations(ParserRuleContext scope) {
        return scope instanceof SubSelectContext || scope instanceof SelectIntoStatementContext
                || scope instanceof SearchedUpdateContext || scope instanceof PositionedUpdateContext
                || scope instanceof SearchedDeleteContext || scope instanceof PositionedDeleteContext
                || scope instanceof MergeStatementContext;
    }

    /** The correlation names one block defines itself, each to the table it stands for. */
    static Map<String, String> blockCorrelations(ParserRuleContext block,
            MangledSql mangled) {
        Map<String, String> byCorrelation = new LinkedHashMap<>();
        List<ParserRuleContext> owners = new ArrayList<>(own(block, SingleTableReferenceContext.class));
        if (!(block instanceof SubSelectContext) && !(block instanceof SelectIntoStatementContext)) {
            // A searched UPDATE, DELETE or MERGE names its table and its correlation directly.
            owners.add(block);
        }
        for (ParserRuleContext owner : owners) {
            TableNameContext table = child(owner, TableNameContext.class);
            if (table == null) {
                continue;
            }
            CorrelationNameContext correlation = child(owner, CorrelationNameContext.class);
            if (correlation == null) {
                CorrelationClauseContext clause = child(owner, CorrelationClauseContext.class);
                correlation = clause == null ? null : clause.correlationName();
            }
            if (correlation != null) {
                byCorrelation.put(mangled.restore(correlation.getText()),
                        mangled.restore(table.getText()));
            }
        }
        return byCorrelation;
    }
}
