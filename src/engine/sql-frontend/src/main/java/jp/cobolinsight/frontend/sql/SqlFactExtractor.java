package jp.cobolinsight.frontend.sql;

import jp.cobolinsight.core.sql.SqlStatementKind;
import jp.cobolinsight.core.sql.SqlStatementModel;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.ColumnNameContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.DeleteOperationContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.FullSelectContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.HoldabilityContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.IncludeStatementContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.InsertOperationContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.MultipleRowFetchForClauseContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.ProcedureNameContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.SqlStatementContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.StatementNameContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.TableNameContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.UpdateClauseContext;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.UpdateOperationContext;

import org.antlr.v4.runtime.ParserRuleContext;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static jp.cobolinsight.frontend.sql.SqlStructureInspector.descendants;
import static jp.cobolinsight.frontend.sql.SqlStructureInspector.sourceText;
import static jp.cobolinsight.frontend.sql.ParseTrees.alternativeOf;
import static jp.cobolinsight.frontend.sql.ParseTrees.distinct;
import static jp.cobolinsight.frontend.sql.ParseTrees.nameOf;
import static jp.cobolinsight.frontend.sql.ParseTrees.ownFullSelect;
import static jp.cobolinsight.frontend.sql.ParseTrees.ownQueryBlock;
import static jp.cobolinsight.frontend.sql.ParseTrees.restoreAll;
import static jp.cobolinsight.frontend.sql.ParseTrees.ruleNameOf;
import static jp.cobolinsight.frontend.sql.ColumnReferences.columnRefs;
import static jp.cobolinsight.frontend.sql.ColumnReferences.cteNames;
import static jp.cobolinsight.frontend.sql.RowShapes.hasOrderBy;
import static jp.cobolinsight.frontend.sql.RowShapes.hasWhere;
import static jp.cobolinsight.frontend.sql.RowShapes.insert;
import static jp.cobolinsight.frontend.sql.RowShapes.selectList;
import static jp.cobolinsight.frontend.sql.RowShapes.setPairs;
import static jp.cobolinsight.frontend.sql.TableReferences.cursorName;
import static jp.cobolinsight.frontend.sql.TableReferences.cursorUpdateTable;
import static jp.cobolinsight.frontend.sql.TableReferences.declaredColumns;
import static jp.cobolinsight.frontend.sql.TableReferences.declaredTable;
import static jp.cobolinsight.frontend.sql.TableReferences.intoTargets;
import static jp.cobolinsight.frontend.sql.TableReferences.positionedCursor;
import static jp.cobolinsight.frontend.sql.TableReferences.tableOccurrences;
import static jp.cobolinsight.frontend.sql.TableReferences.targetTable;

/**
 * Reads the kind and the extracted facts of one statement off the Db2z parse tree, so a rule can
 * ask the model what the statement does instead of parsing its text again. Every name and every
 * excerpt is handed back with the host variables and the Japanese identifiers restored to their
 * original spelling by {@link MangledSql#restore}.
 *
 * <p>The kind comes from the name of the grammar rule the statement matched, not from a chain of
 * accessor calls: {@code sqlStatement} lists ninety alternatives, and naming each one by hand
 * would be ninety lines that say what the rule name already says.</p>
 *
 * <p>A fact belongs to the statement itself, never to a block nested inside it. A subquery's
 * WHERE is not the statement's WHERE, a common table expression's select list is not the
 * statement's select list, and a correlation name is read in the block that defines it.</p>
 */
final class SqlFactExtractor {

    /** The grammar rule of a statement alternative, to the kind that rule stands for. */
    private static final Map<String, SqlStatementKind> KIND_BY_RULE = kindByRule();

    /** The statement rules that are DDL without their name starting with create or alter. */
    private static final Set<String> DDL_RULES = Set.of("dropStatement", "grantStatement",
            "revokeStatement", "commentStatement", "labelStatement", "renameStatement",
            "declareGlobalTemporaryTableStatement");

    /** The kinds whose SQL text is built at run time, so no table can be named. */
    private static final Set<SqlStatementKind> DYNAMIC = Set.of(SqlStatementKind.PREPARE,
            SqlStatementKind.EXECUTE, SqlStatementKind.EXECUTE_IMMEDIATE);

    /** The kinds that name a table without accessing a row of it, or without being understood. */
    private static final Set<SqlStatementKind> NO_ACCESS = Set.of(SqlStatementKind.DECLARE_TABLE,
            SqlStatementKind.DDL, SqlStatementKind.OTHER);

    /** The kinds whose own query block is the statement's, so its clauses are the statement's. */
    static final Set<SqlStatementKind> QUERY_SHAPED = Set.of(SqlStatementKind.SELECT,
            SqlStatementKind.SELECT_INTO, SqlStatementKind.DECLARE_CURSOR,
            // An INSERT ... SELECT owns the query it reads its rows from.
            SqlStatementKind.INSERT);

    /** What a dynamic statement books instead of a table it cannot name. */
    private static final String UNKNOWN_TABLE = "?";

    /** The order the access letters are written in. */
    private static final String LETTERS = "RCUD";

    /**
     * A WITH UR, CS, RS or RR clause. The lookahead is what keeps a common table expression named
     * {@code UR} out: a CTE name is followed by AS or by its column list.
     */
    private static final Pattern ISOLATION =
            Pattern.compile("(?i)\\bWITH\\s+(UR|CS|RS|RR)\\b(?!\\s*(?:AS\\b|\\())");

    /** {@code FOR n ROWS} of a multi-row INSERT, which the grammar reads as one unsplit clause. */
    private static final Pattern INSERT_ROWSET =
            Pattern.compile("(?i)\\bFOR\\s+(?::(HV\\d+)|(\\d{1,9}))\\s+ROWS?\\b");

    /** An OPTIMIZE standing right in front of such a clause, which makes it another clause. */
    private static final Pattern OPTIMIZE_BEFORE = Pattern.compile("(?i)\\bOPTIMIZE\\s+$");

    private static final Pattern HOST_TOKEN = Pattern.compile(":(HV\\d+)");

    private SqlFactExtractor() {
    }

    /** The kind of the statement, read from the grammar rule its alternative matched. */
    static SqlStatementKind kindOf(SqlStatementContext statement) {
        ParserRuleContext alternative = alternativeOf(statement);
        if (alternative == null) {
            return SqlStatementKind.OTHER;
        }
        String rule = ruleNameOf(alternative);
        if (rule.equals("query")) {
            ParserRuleContext query = alternativeOf(alternative);
            return query != null && ruleNameOf(query).equals("selectIntoStatement")
                    ? SqlStatementKind.SELECT_INTO : SqlStatementKind.SELECT;
        }
        if (rule.startsWith("create") || rule.startsWith("alter") || DDL_RULES.contains(rule)) {
            return SqlStatementKind.DDL;
        }
        return KIND_BY_RULE.getOrDefault(rule, SqlStatementKind.OTHER);
    }

    /** Fills every fact the parse tree can supply. */
    static void extract(SqlStatementModel.Builder facts, SqlStatementContext statement,
            MangledSql mangled, SqlStatementKind kind) {
        ParserRuleContext block = ownQueryBlock(statement, kind);
        FullSelectContext fullSelect = ownFullSelect(statement, kind);
        List<TableNameContext> occurrences = tableOccurrences(statement);
        List<String> names = restoreAll(occurrences, mangled);
        List<UpdateClauseContext> updates = descendants(statement, UpdateClauseContext.class);
        Map<ParserRuleContext, Map<String, String>> correlations = new HashMap<>();
        List<String> cteNames = cteNames(statement, mangled);
        String cursorTable = updates.isEmpty() || kind != SqlStatementKind.DECLARE_CURSOR ? null
                : cursorUpdateTable(updates, block, mangled);
        Map<String, String> access = tableAccess(kind, names,
                names.indexOf(targetTable(statement, mangled, kind)), cursorTable,
                targetLetters(statement, kind));
        facts.referencedTables(access.isEmpty() ? List.of() : distinct(names))
                .tableAccess(access)
                .cursorName(cursorName(statement, mangled))
                .positionedCursor(positionedCursor(statement, mangled))
                .intoTargets(intoTargets(statement, mangled))
                .cteNames(cteNames)
                .columnRefs(columnRefs(statement, mangled, correlations, cteNames))
                .selectList(selectList(block, mangled))
                .setPairs(setPairs(statement, mangled))
                .declaredTable(declaredTable(statement, mangled))
                .declaredColumns(declaredColumns(statement, mangled))
                .includeMember(includeMember(statement, mangled))
                .procedureName(kind == SqlStatementKind.CALL ? nameOf(statement, mangled,
                        ProcedureNameContext.class) : null)
                .statementName(nameOf(statement, mangled, StatementNameContext.class))
                .withHold(withHold(statement))
                .forUpdate(!updates.isEmpty(), forUpdateColumns(updates, mangled))
                .hasWhere(hasWhere(statement, kind, block, fullSelect))
                .hasOrderBy(hasOrderBy(block, fullSelect))
                .dynamic(DYNAMIC.contains(kind))
                .isolation(isolationOf(sourceText(statement)));
        if (kind == SqlStatementKind.INSERT) {
            insert(facts, statement.insertStatement(), mangled);
        }
        rowset(facts, statement, mangled, kind);
    }

    /**
     * Which letters of R, C, U and D each table is accessed with, merged per table and written in
     * that order. Shared by the two analysis paths, because a degraded statement knows its kind
     * and its tables just as a parsed one does.
     *
     * @param occurrences the tables in source order, one entry per place the statement names one
     * @param targetIndex the occurrence the statement writes, or -1 when it writes none
     * @param cursorTable the table a FOR UPDATE cursor updates; null when there is none
     * @param targetLetters what the statement's own text says it does to its target, where the
     *                      kind alone does not say — the branches of a MERGE, the mode of a LOCK
     *                      TABLE; null leaves the decision to the kind
     */
    static Map<String, String> tableAccess(SqlStatementKind kind, List<String> occurrences,
            int targetIndex, String cursorTable, String targetLetters) {
        if (DYNAMIC.contains(kind)) {
            return Map.of(UNKNOWN_TABLE, UNKNOWN_TABLE);
        }
        if (NO_ACCESS.contains(kind)) {
            // A declaration names a table without reading or writing a row of it, and a statement
            // the tool only recognises as OTHER is not understood well enough to claim an access.
            return Map.of();
        }
        String written = targetLetters != null ? targetLetters : switch (kind) {
            case INSERT -> "C";
            case UPDATE -> "U";
            case DELETE -> "D";
            // A MERGE whose branches neither path could read still writes the row it matched.
            case MERGE -> "CU";
            // An EXCLUSIVE lock is taken to write the table; a SHARE lock reads it.
            case LOCK_TABLE -> "U";
            case TRUNCATE -> "D";
            default -> null;
        };
        Map<String, Set<Character>> letters = new LinkedHashMap<>();
        for (int i = 0; i < occurrences.size(); i++) {
            String name = occurrences.get(i);
            add(letters, name, i == targetIndex && written != null ? written : "R");
            if (name.equals(cursorTable)) {
                add(letters, name, "U");
            }
        }
        Map<String, String> access = new LinkedHashMap<>();
        letters.forEach((name, set) -> access.put(name, order(set)));
        return access;
    }

    /**
     * What the parse tree says the statement does to the table it writes, where its kind alone
     * leaves it open: the branches a MERGE carries, and the mode a LOCK TABLE takes.
     */
    private static String targetLetters(SqlStatementContext statement, SqlStatementKind kind) {
        return switch (kind) {
            case MERGE -> mergeLetters(
                    !descendants(statement, InsertOperationContext.class).isEmpty(),
                    !descendants(statement, UpdateOperationContext.class).isEmpty(),
                    !descendants(statement, DeleteOperationContext.class).isEmpty());
            case LOCK_TABLE -> statement.lockTableStatement().SHARE() == null ? null : "R";
            default -> null;
        };
    }

    /**
     * The letters the branches of a MERGE book on its target: a WHEN NOT MATCHED THEN INSERT
     * creates rows, a THEN UPDATE updates them and a THEN DELETE deletes them. Null for a merge
     * whose branches the caller could not read, which leaves the letters to the kind.
     */
    static String mergeLetters(boolean inserts, boolean updates, boolean deletes) {
        String letters = (inserts ? "C" : "") + (updates ? "U" : "") + (deletes ? "D" : "");
        return letters.isEmpty() ? null : letters;
    }

    private static void add(Map<String, Set<Character>> letters, String name, String added) {
        Set<Character> set = letters.computeIfAbsent(name, key -> new TreeSet<>());
        for (int i = 0; i < added.length(); i++) {
            set.add(added.charAt(i));
        }
    }

    private static String order(Set<Character> set) {
        StringBuilder out = new StringBuilder(set.size());
        for (int i = 0; i < LETTERS.length(); i++) {
            if (set.contains(LETTERS.charAt(i))) {
                out.append(LETTERS.charAt(i));
            }
        }
        return out.toString();
    }

    private static String includeMember(SqlStatementContext statement, MangledSql mangled) {
        IncludeStatementContext include = statement.includeStatement();
        return include == null ? null : mangled.restore(include.memberName().getText());
    }

    /** WITH HOLD on a cursor declaration. WITHOUT HOLD matches the same rule and does not count. */
    private static boolean withHold(SqlStatementContext statement) {
        for (HoldabilityContext holdability : descendants(statement, HoldabilityContext.class)) {
            if (holdability.WITH() != null && holdability.WITHOUT() == null) {
                return true;
            }
        }
        return false;
    }

    private static List<String> forUpdateColumns(List<UpdateClauseContext> updates,
            MangledSql mangled) {
        List<String> columns = new ArrayList<>();
        for (UpdateClauseContext update : updates) {
            for (ColumnNameContext column : update.columnName()) {
                columns.add(mangled.restore(column.getText()));
            }
        }
        return columns;
    }

    /**
     * The isolation level of a WITH UR, CS, RS or RR clause, read from the text rather than the
     * tree for the same reason {@code hasWithUr} is: right after "FROM table" the grammar also
     * fits "WITH UR" as a correlation name plus a correlation clause, and then no isolationClause
     * node exists to find.
     */
    static String isolationOf(String text) {
        Matcher matcher = ISOLATION.matcher(SqlTextScanner.maskStringLiterals(text));
        return matcher.find() ? matcher.group(1).toUpperCase(Locale.ROOT) : null;
    }

    /** The row count of a multi-row FETCH or INSERT, as a literal or as the host variable's name. */
    private static void rowset(SqlStatementModel.Builder facts, SqlStatementContext statement,
            MangledSql mangled, SqlStatementKind kind) {
        List<MultipleRowFetchForClauseContext> clauses =
                descendants(statement, MultipleRowFetchForClauseContext.class);
        if (!clauses.isEmpty()) {
            MultipleRowFetchForClauseContext clause = clauses.get(0);
            if (clause.INTEGERLITERAL() != null) {
                facts.rowsetSize(rowCount(clause.INTEGERLITERAL().getText()));
            } else if (clause.hostVariable() != null) {
                List<String> names = hostVariableNames(mangled, clause.hostVariable().getText());
                facts.rowsetHostVariable(names.isEmpty() ? null : names.get(0));
            }
            return;
        }
        if (kind == SqlStatementKind.INSERT) {
            insertRowset(facts, sourceText(statement), mangled);
        }
    }

    /**
     * The {@code FOR n ROWS} of a multi-row INSERT, read from the text. The Db2 grammar takes that
     * clause only with an ATOMIC phrase behind it, so most of the field's multi-row inserts reach
     * this by the degraded path.
     */
    static void insertRowset(SqlStatementModel.Builder facts, String text, MangledSql mangled) {
        String scanned = SqlTextScanner.maskStringLiterals(text);
        Matcher matcher = INSERT_ROWSET.matcher(scanned);
        while (matcher.find()) {
            // OPTIMIZE FOR n ROWS counts rows the optimizer should plan for, not rows to write.
            if (OPTIMIZE_BEFORE.matcher(scanned.substring(0, matcher.start())).find()) {
                continue;
            }
            if (matcher.group(2) != null) {
                facts.rowsetSize(rowCount(matcher.group(2)));
            } else {
                List<String> names = hostVariableNames(mangled, ":" + matcher.group(1));
                facts.rowsetHostVariable(names.isEmpty() ? null : names.get(0));
            }
            return;
        }
    }

    private static Integer rowCount(String literal) {
        try {
            return Integer.valueOf(literal);
        } catch (NumberFormatException e) {
            // A row count no int can hold is no row count; the statement keeps its other facts.
            return null;
        }
    }

    /** The original data names of the host variables the text holds, in the order it writes them. */
    static List<String> hostVariableNames(MangledSql mangled, String text) {
        List<String> names = new ArrayList<>();
        Matcher matcher = HOST_TOKEN.matcher(text);
        while (matcher.find()) {
            HostVariableReference reference = mangled.reference(matcher.group(1));
            if (reference != null) {
                names.add(reference.dataName());
            }
        }
        return names;
    }

    private static Map<String, SqlStatementKind> kindByRule() {
        Map<String, SqlStatementKind> byRule = new LinkedHashMap<>();
        byRule.put("insertStatement", SqlStatementKind.INSERT);
        byRule.put("updateStatement", SqlStatementKind.UPDATE);
        byRule.put("deleteStatement", SqlStatementKind.DELETE);
        byRule.put("mergeStatement", SqlStatementKind.MERGE);
        byRule.put("declareCursorStatement", SqlStatementKind.DECLARE_CURSOR);
        byRule.put("openStatement", SqlStatementKind.OPEN);
        byRule.put("fetchStatement", SqlStatementKind.FETCH);
        byRule.put("closeStatement", SqlStatementKind.CLOSE);
        byRule.put("commitStatement", SqlStatementKind.COMMIT);
        byRule.put("rollbackStatement", SqlStatementKind.ROLLBACK);
        byRule.put("savepointStatement", SqlStatementKind.SAVEPOINT);
        byRule.put("releaseSavepointStatement", SqlStatementKind.RELEASE_SAVEPOINT);
        byRule.put("callStatement", SqlStatementKind.CALL);
        byRule.put("lockTableStatement", SqlStatementKind.LOCK_TABLE);
        byRule.put("setAssignmentStatement", SqlStatementKind.SET);
        byRule.put("setConnectionStatement", SqlStatementKind.SET);
        byRule.put("setEncryptionPasswordStatement", SqlStatementKind.SET);
        byRule.put("setPathStatement", SqlStatementKind.SET);
        byRule.put("setSchemaStatement", SqlStatementKind.SET);
        byRule.put("setSessionTimezoneStatement", SqlStatementKind.SET);
        byRule.put("setSpecialRegisterStatement", SqlStatementKind.SET);
        byRule.put("valuesIntoStatement", SqlStatementKind.VALUES_INTO);
        byRule.put("prepareStatement", SqlStatementKind.PREPARE);
        byRule.put("executeStatement", SqlStatementKind.EXECUTE);
        byRule.put("executeImmediateStatement", SqlStatementKind.EXECUTE_IMMEDIATE);
        byRule.put("describeStatement", SqlStatementKind.DESCRIBE);
        byRule.put("wheneverStatement", SqlStatementKind.WHENEVER);
        byRule.put("includeStatement", SqlStatementKind.INCLUDE);
        byRule.put("declareTableStatement", SqlStatementKind.DECLARE_TABLE);
        byRule.put("declareStatementStatement", SqlStatementKind.DECLARE_STATEMENT);
        byRule.put("declareVariableStatement", SqlStatementKind.DECLARE_VARIABLE);
        byRule.put("beginDeclareSectionStatement", SqlStatementKind.BEGIN_DECLARE_SECTION);
        byRule.put("endDeclareSectionStatement", SqlStatementKind.END_DECLARE_SECTION);
        byRule.put("getDiagnosticsStatement", SqlStatementKind.GET_DIAGNOSTICS);
        byRule.put("connectStatement", SqlStatementKind.CONNECT);
        byRule.put("truncateStatement", SqlStatementKind.TRUNCATE);
        byRule.put("allocateCursorStatement", SqlStatementKind.ALLOCATE_CURSOR);
        byRule.put("associateLocatorsStatement", SqlStatementKind.ASSOCIATE_LOCATORS);
        return Map.copyOf(byRule);
    }
}
