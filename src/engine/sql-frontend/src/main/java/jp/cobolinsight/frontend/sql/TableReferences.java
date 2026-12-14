package jp.cobolinsight.frontend.sql;

import jp.cobolinsight.core.sql.SqlDeclaredColumn;
import jp.cobolinsight.core.sql.SqlStatementKind;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.AlterTableColumnDefinitionContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.AlterTableNameContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.AlterTableStatementContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.ColumnNameContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.CommonTableExpressionContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.CorrelationNameContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.CreateTableColumnDefinitionContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.CursorNameContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.DataTypeContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.DeclareTableStatementContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.FetchTargetVariableContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.FromClauseContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.InsertStatementContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.IntoClauseContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.LockTableStatementContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.MergeStatementContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.MultipleRowFetchIntoClauseContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.NotNullPhraseContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.PositionedDeleteContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.PositionedUpdateContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.SearchedDeleteContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.SearchedUpdateContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.SelectColumnsContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.SingleTableReferenceContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.SqlStatementContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.TableNameContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.TableReferenceContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.TruncateStatementContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.UpdateClauseContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.ValuesIntoTargetVariableContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.WhereCurrentOfPhraseContext;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.ParseTree;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static jp.cobolinsight.frontend.sql.SqlStructureInspector.descendants;
import static jp.cobolinsight.frontend.sql.ParseTrees.alternativeOf;
import static jp.cobolinsight.frontend.sql.ParseTrees.child;
import static jp.cobolinsight.frontend.sql.ParseTrees.excerpt;
import static jp.cobolinsight.frontend.sql.ParseTrees.nameOf;
import static jp.cobolinsight.frontend.sql.ParseTrees.own;
import static jp.cobolinsight.frontend.sql.ColumnReferences.blockCorrelations;
import static jp.cobolinsight.frontend.sql.ColumnReferences.qualifierOf;
import static jp.cobolinsight.frontend.sql.SqlFactExtractor.hostVariableNames;

/** The tables a statement names: the ones it reads or changes, the cursor's update target and the declared table. */
final class TableReferences {

    private TableReferences() {
    }

    /**
     * Every place the statement names a table, in source order. A {@code tableName} that qualifies
     * a column (as in {@code Z.SOKO_CD}) or a star ({@code J.*}) names a correlation, and so does a
     * name a FROM clause or a common table expression of this statement defines: none of them is
     * a table.
     */
    static List<TableNameContext> tableOccurrences(SqlStatementContext statement) {
        Set<String> notTables = new LinkedHashSet<>();
        for (CommonTableExpressionContext cte
                : descendants(statement, CommonTableExpressionContext.class)) {
            TableNameContext name = child(cte, TableNameContext.class);
            if (name != null) {
                notTables.add(name.getText());
            }
        }
        Set<String> correlations = new LinkedHashSet<>();
        for (CorrelationNameContext correlation
                : descendants(statement, CorrelationNameContext.class)) {
            correlations.add(correlation.getText());
        }
        List<TableNameContext> occurrences = new ArrayList<>();
        for (TableNameContext table : descendants(statement, TableNameContext.class)) {
            if (table.getParent() instanceof ColumnNameContext
                    || table.getParent() instanceof SelectColumnsContext
                    || notTables.contains(table.getText())) {
                continue;
            }
            // A correlation name is excluded by its spelling, which a real table may share:
            // FROM STOCK STOCK names the table once and the correlation once. Only an occurrence
            // outside a table-reference position can be the correlation.
            if (correlations.contains(table.getText()) && !isTableReference(table)) {
                continue;
            }
            occurrences.add(table);
        }
        return occurrences;
    }

    /** Whether the occurrence stands where the grammar puts a table and nothing else. */
    private static boolean isTableReference(TableNameContext table) {
        ParserRuleContext parent = table.getParent();
        return parent instanceof SingleTableReferenceContext
                || parent instanceof TableReferenceContext
                || parent instanceof FromClauseContext
                || parent instanceof InsertStatementContext
                || parent instanceof SearchedUpdateContext
                || parent instanceof PositionedUpdateContext
                || parent instanceof SearchedDeleteContext
                || parent instanceof PositionedDeleteContext
                || parent instanceof MergeStatementContext
                || parent instanceof LockTableStatementContext
                || parent instanceof TruncateStatementContext;
    }

    /** The table a DML statement writes: the one its own rule names, not one of a subquery. */
    static String targetTable(SqlStatementContext statement, MangledSql mangled,
            SqlStatementKind kind) {
        ParserRuleContext owner = switch (kind) {
            case INSERT -> statement.insertStatement();
            case UPDATE -> alternativeOf(statement.updateStatement());
            case DELETE -> alternativeOf(statement.deleteStatement());
            case MERGE -> statement.mergeStatement();
            case LOCK_TABLE -> statement.lockTableStatement();
            case TRUNCATE -> statement.truncateStatement();
            default -> null;
        };
        TableNameContext table = owner == null ? null : child(owner, TableNameContext.class);
        return table == null ? null : mangled.restore(table.getText());
    }

    /**
     * The one table a FOR UPDATE cursor may update: the table a FOR UPDATE OF column is qualified
     * with, and otherwise the first table of the cursor query's own FROM clause.
     */
    static String cursorUpdateTable(List<UpdateClauseContext> updates,
            ParserRuleContext block, MangledSql mangled) {
        // The FOR UPDATE clause hangs off the select statement, outside the block that defines the
        // correlations, so the qualifier is looked up in the cursor query's own block by hand.
        Map<String, String> byCorrelation =
                block == null ? Map.of() : blockCorrelations(block, mangled);
        for (UpdateClauseContext update : updates) {
            for (ColumnNameContext column : update.columnName()) {
                String qualifier = qualifierOf(column, mangled);
                if (qualifier != null) {
                    return byCorrelation.getOrDefault(qualifier, qualifier);
                }
            }
        }
        FromClauseContext from = block == null ? null : child(block, FromClauseContext.class);
        List<TableNameContext> tables = from == null ? List.of() : own(from, TableNameContext.class);
        return tables.isEmpty() ? null : mangled.restore(tables.get(0).getText());
    }

    static String cursorName(SqlStatementContext statement, MangledSql mangled) {
        return nameOf(statement, mangled, CursorNameContext.class);
    }

    static String positionedCursor(SqlStatementContext statement, MangledSql mangled) {
        List<WhereCurrentOfPhraseContext> positioned =
                descendants(statement, WhereCurrentOfPhraseContext.class);
        return positioned.isEmpty() ? null
                : mangled.restore(positioned.get(0).cursorName().getText());
    }

    /**
     * The original data names of the host variables the INTO list names, in source order. The four
     * clauses that carry one — SELECT INTO, single-row FETCH, multi-row FETCH and VALUES INTO —
     * are gathered and put back in the order the statement writes them. A target is the data name
     * alone; its indicator variable belongs to the binding, not to this list. An INTO DESCRIPTOR
     * names no target, so the descriptor area is not one.
     */
    static List<String> intoTargets(SqlStatementContext statement, MangledSql mangled) {
        List<ParserRuleContext> clauses = new ArrayList<>();
        clauses.addAll(descendants(statement, IntoClauseContext.class));
        clauses.addAll(descendants(statement, FetchTargetVariableContext.class));
        for (MultipleRowFetchIntoClauseContext into
                : descendants(statement, MultipleRowFetchIntoClauseContext.class)) {
            if (into.DESCRIPTOR() == null) {
                clauses.add(into);
            }
        }
        clauses.addAll(descendants(statement, ValuesIntoTargetVariableContext.class));
        clauses.sort(Comparator.comparingInt(clause -> clause.getStart().getStartIndex()));
        List<String> names = new ArrayList<>();
        for (ParserRuleContext clause : clauses) {
            names.addAll(hostVariableNames(mangled, clause.getText()));
        }
        return names;
    }

    /**
     * The table a DECLARE TABLE, a CREATE TABLE or an ALTER TABLE that adds a column declares, as
     * the statement writes it.
     */
    static String declaredTable(SqlStatementContext statement, MangledSql mangled) {
        DeclareTableStatementContext declare = statement.declareTableStatement();
        ParserRuleContext owner = declare != null ? declare : statement.createTableStatement();
        if (owner == null) {
            return alteredTable(statement, mangled);
        }
        TableNameContext table = child(owner, TableNameContext.class);
        return table == null ? null : mangled.restore(table.getText());
    }

    /**
     * The table an {@code ALTER TABLE … ADD COLUMN} adds its column to. A column added there
     * belongs to the table as much as one the CREATE TABLE wrote, and a rule checking a reference
     * against the declared columns has to see it. An ALTER that adds no column declares nothing.
     * The name is a rule of its own in the grammar, so it is not the tableName the others carry.
     */
    private static String alteredTable(SqlStatementContext statement, MangledSql mangled) {
        AlterTableStatementContext alter = statement.alterTableStatement();
        if (alter == null
                || descendants(alter, AlterTableColumnDefinitionContext.class).isEmpty()) {
            return null;
        }
        AlterTableNameContext name = child(alter, AlterTableNameContext.class);
        return name == null ? null : mangled.restore(name.getText());
    }

    /**
     * The columns of a DECLARE TABLE, a CREATE TABLE or an {@code ALTER TABLE … ADD COLUMN}, each
     * with its type and nullability.
     */
    static List<SqlDeclaredColumn> declaredColumns(SqlStatementContext statement,
            MangledSql mangled) {
        List<SqlDeclaredColumn> columns = new ArrayList<>();
        DeclareTableStatementContext declare = statement.declareTableStatement();
        if (declare != null) {
            // The three parts of one column stand side by side under the statement, so the
            // children are walked in order rather than indexed: NOT NULL is optional per column.
            String name = null;
            String type = "";
            boolean nullable = true;
            for (int i = 0; i < declare.getChildCount(); i++) {
                ParseTree part = declare.getChild(i);
                if (part instanceof ColumnNameContext column) {
                    if (name != null) {
                        columns.add(new SqlDeclaredColumn(name, type, nullable));
                    }
                    name = mangled.restore(column.getText());
                    type = "";
                    nullable = true;
                } else if (name == null) {
                    continue;
                } else if (part instanceof DataTypeContext dataType) {
                    type = excerpt(dataType, mangled);
                } else if (part instanceof NotNullPhraseContext) {
                    nullable = false;
                }
            }
            if (name != null) {
                columns.add(new SqlDeclaredColumn(name, type, nullable));
            }
        }
        for (CreateTableColumnDefinitionContext definition
                : descendants(statement, CreateTableColumnDefinitionContext.class)) {
            DataTypeContext dataType = definition.dataType();
            columns.add(new SqlDeclaredColumn(mangled.restore(definition.columnName().getText()),
                    dataType == null ? "" : excerpt(dataType, mangled),
                    // getText drops the layout, so NOT NULL reads as one word here.
                    !definition.getText().toUpperCase(Locale.ROOT).contains("NOTNULL")));
        }
        for (AlterTableColumnDefinitionContext definition
                : descendants(statement, AlterTableColumnDefinitionContext.class)) {
            // The added column names its type without going through the dataType rule.
            ParserRuleContext type = definition.builtInType() != null
                    ? definition.builtInType() : definition.distinctTypeName();
            columns.add(new SqlDeclaredColumn(mangled.restore(definition.columnName().getText()),
                    type == null ? "" : excerpt(type, mangled),
                    !definition.getText().toUpperCase(Locale.ROOT).contains("NOTNULL")));
        }
        return columns;
    }
}
