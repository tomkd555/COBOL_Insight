package jp.cobolinsight.frontend.sql;

import jp.cobolinsight.core.sql.CursorSignals;
import jp.cobolinsight.core.sql.SqlAnalysis;
import jp.cobolinsight.core.sql.SqlStatementKind;
import jp.cobolinsight.core.sql.SqlStatementModel;
import jp.cobolinsight.core.sql.SqlStructureSignals;
import jp.cobolinsight.core.sql.WheneverClause;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLLexer;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser;
import jp.cobolinsight.frontend.sql.gen.DB2zSQLParser.SqlStatementContext;

import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static jp.cobolinsight.frontend.sql.StatementText.NAME;
import static jp.cobolinsight.frontend.sql.StatementText.cursorNameOf;
import static jp.cobolinsight.frontend.sql.StatementText.kindOf;
import static jp.cobolinsight.frontend.sql.StatementText.positionedCursorOf;
import static jp.cobolinsight.frontend.sql.StatementText.tablesOf;

/**
 * Parses one embedded SQL statement with the MAPA Db2 for z/OS grammar and reads the statement
 * kind, the referenced tables, the host variables (restored to their original data names) and
 * the Db2 clauses off the parse tree.
 *
 * <p>Host variables are mangled to {@code :HVn} first, because the grammar's identifier token
 * does not accept the Japanese data names this tool has to handle.</p>
 *
 * <p>A statement the grammar will not take is never thrown away. Whatever stops the full parse —
 * a ':' the mangler could not read, an empty block, a syntax error, a statement the grammar
 * recognises as nothing — yields a {@link SqlAnalysis#DEGRADED} result whose kind, tables and
 * cursor name come from a keyword scan, so the kind-level rules and the graph still see it.</p>
 */
public final class SqlStatementAnalyzer {

    /**
     * The table a CREATE TABLE names. A declaration the grammar will not take still says which table
     * it is about, and an inventory of the estate is built from that: without it a table whose only
     * declaration carries a clause the grammar refuses is absent from the graph altogether.
     */
    private static final Pattern CREATED_TABLE =
            Pattern.compile("(?i)^\\s*CREATE\\s+TABLE\\s+(" + NAME + ")");

    private static final Pattern FOR_UPDATE = Pattern.compile("(?i)\\bFOR\\s+UPDATE\\b");

    /** The branches of a MERGE, which say whether it creates, updates or deletes rows. */
    private static final Pattern THEN_INSERT = Pattern.compile("(?i)\\bTHEN\\s+INSERT\\b");
    private static final Pattern THEN_UPDATE = Pattern.compile("(?i)\\bTHEN\\s+UPDATE\\b");
    private static final Pattern THEN_DELETE = Pattern.compile("(?i)\\bTHEN\\s+DELETE\\b");

    /** A LOCK TABLE in SHARE MODE, which takes a read lock and changes no row. */
    private static final Pattern SHARE_MODE = Pattern.compile("(?i)\\bIN\\s+SHARE\\s+MODE\\b");

    /** The runs of layout the grammar ignores, collapsed so an excerpt stays on one line. */
    private static final Pattern BLANKS = Pattern.compile("\\s+");

    /** The kinds whose first table is the one they write; every other table they name they read. */
    private static final Set<SqlStatementKind> WRITES_ITS_FIRST_TABLE =
            Set.of(SqlStatementKind.INSERT, SqlStatementKind.UPDATE, SqlStatementKind.DELETE,
                    SqlStatementKind.MERGE, SqlStatementKind.LOCK_TABLE,
                    SqlStatementKind.TRUNCATE);

    private final HostVariableMangler mangler = new HostVariableMangler();

    public SqlAnalysisResult analyze(SqlBlock block) {
        String text = statementText(block);
        SqlAnalysisResult result = analyzeStatement(text);
        // WHENEVER is a text read on the statement as the source spells it, so both paths get it.
        result.facts().whenever(WheneverClause.clauseOf(text));
        return result;
    }

    /**
     * The block text with the lines that are not statement text blanked out. A COBOL comment line
     * standing inside the block belongs to the program, and a block that starts in the indicator
     * area or before it — a bare SQL script statement, laid out in no columns at all — carries no
     * line of that shape to blank.
     */
    private static String statementText(SqlBlock block) {
        return block.start().column() > SqlTextScanner.INDICATOR_COLUMN
                ? SqlTextScanner.maskCobolCommentLines(block.sqlText()) : block.sqlText();
    }

    private SqlAnalysisResult analyzeStatement(String text) {
        MangledSql mangled = mangler.mangle(SqlTextScanner.maskComments(text));
        if (!mangled.diagnostics().isEmpty()) {
            return degraded(mangled, mangled.diagnostics().get(0));
        }
        // The grammar ignores layout, but collapsing it keeps the predicate excerpts on one line.
        String sql = BLANKS.matcher(mangled.sql()).replaceAll(" ").trim();
        if (sql.isEmpty()) {
            return degraded(mangled, "EXEC SQL の中身がありません");
        }
        ErrorCollector errors = new ErrorCollector();
        DB2zSQLLexer lexer = new DB2zSQLLexer(CharStreams.fromString(sql));
        lexer.removeErrorListeners();
        lexer.addErrorListener(errors);
        DB2zSQLParser parser = new DB2zSQLParser(new CommonTokenStream(lexer));
        parser.removeErrorListeners();
        parser.addErrorListener(errors);
        List<SqlStatementContext> statements = parser.startRule().sqlStatement();
        if (errors.firstMessage != null) {
            // The message quotes the input it broke on, so the tokens inside it go back to the
            // data names the program wrote before a reader ever sees them.
            return degraded(mangled, "Db2 文法が受け付けませんでした: "
                    + mangled.restoreInMessage(errors.firstMessage));
        }
        if (statements.isEmpty()) {
            return degraded(mangled, "SQL 文を認識できませんでした");
        }
        if (statements.size() > 1) {
            // Keeping the first would drop the rest without a word; the keyword scan at least
            // books the tables of all of them.
            return degraded(mangled, "1 つのブロックに SQL 文が " + statements.size()
                    + " 文あります");
        }
        return analyzed(mangled, statements.get(0));
    }

    /** Everything the parse tree of an accepted statement says. */
    private static SqlAnalysisResult analyzed(MangledSql mangled, SqlStatementContext statement) {
        SqlStatementKind kind = SqlFactExtractor.kindOf(statement);
        Optional<CursorSignals> cursor = statement.declareCursorStatement() == null
                ? Optional.empty()
                : Optional.of(SqlStructureInspector.cursorSignals(
                        statement.declareCursorStatement(), mangled));
        // Only a query-shaped statement carries the predicate signals S001 and S002 read, and an
        // INSERT ... SELECT is one: the query it reads its rows from is its own.
        boolean queryShaped = SqlFactExtractor.QUERY_SHAPED.contains(kind);
        SqlStatementModel.Builder facts = new SqlStatementModel.Builder().kind(kind);
        SqlFactExtractor.extract(facts, statement, mangled, kind);
        return new SqlAnalysisResult(SqlAnalysis.FULL, null, mangled.sql(),
                mangled.hostVariables(),
                SqlStructureInspector.signals(statement, mangled, cursor, queryShaped), facts);
    }

    /**
     * What a keyword scan can recover from a statement the grammar would not take: the kind, the
     * tables and how they are accessed, the cursor name and whatever the mangler already read.
     *
     * <p>The scan runs over the text with the string literals blanked out, so a
     * {@code 'FROM SHIPPING'} in a predicate does not book a table. The model keeps the text as
     * the mangler left it.</p>
     */
    private static SqlAnalysisResult degraded(MangledSql mangled, String diagnostic) {
        String text = SqlTextScanner.maskStringLiterals(
                BLANKS.matcher(mangled.sql()).replaceAll(" ").trim());
        SqlStatementKind kind = kindOf(text);
        List<String> tables = tablesOf(mangled, text);
        int target = WRITES_ITS_FIRST_TABLE.contains(kind) && !tables.isEmpty() ? 0 : -1;
        String cursorTable = kind == SqlStatementKind.DECLARE_CURSOR && !tables.isEmpty()
                && FOR_UPDATE.matcher(text).find() ? tables.get(0) : null;
        Map<String, String> access = SqlFactExtractor.tableAccess(kind, tables, target, cursorTable,
                targetLetters(kind, text));
        SqlStatementModel.Builder facts = new SqlStatementModel.Builder()
                .kind(kind)
                .referencedTables(access.isEmpty() ? List.of()
                        : List.copyOf(new LinkedHashSet<>(tables)))
                .cursorName(cursorNameOf(mangled, text))
                .positionedCursor(positionedCursorOf(mangled, text))
                .tableAccess(access)
                .dynamic(kind == SqlStatementKind.PREPARE || kind == SqlStatementKind.EXECUTE
                        || kind == SqlStatementKind.EXECUTE_IMMEDIATE);
        if (kind == SqlStatementKind.INSERT) {
            // A multi-row INSERT is exactly what this grammar will not take, so its row count is
            // read here or nowhere.
            SqlFactExtractor.insertRowset(facts, text, mangled);
        }
        Matcher created = CREATED_TABLE.matcher(text);
        if (kind == SqlStatementKind.DDL && created.find()) {
            // The name only: no column of the declaration was read, and declaredColumns stays empty
            // so that nothing takes this for the column list of the table.
            facts.declaredTable(mangled.restore(created.group(1)));
        }
        return new SqlAnalysisResult(SqlAnalysis.DEGRADED, diagnostic, mangled.sql(),
                mangled.hostVariables(), SqlStructureSignals.empty(), facts);
    }

    /**
     * What the text says about the letters the statement books on the table it writes, where its
     * kind alone does not say: the branches a MERGE carries, and the mode a LOCK TABLE takes. Null
     * where the scan reads nothing of the sort, and the kind decides on its own.
     */
    private static String targetLetters(SqlStatementKind kind, String text) {
        return switch (kind) {
            case MERGE -> SqlFactExtractor.mergeLetters(THEN_INSERT.matcher(text).find(),
                    THEN_UPDATE.matcher(text).find(), THEN_DELETE.matcher(text).find());
            case LOCK_TABLE -> SHARE_MODE.matcher(text).find() ? "R" : null;
            default -> null;
        };
    }

    /** Keeps the first syntax error and keeps ANTLR from writing to the console. */
    private static final class ErrorCollector extends BaseErrorListener {

        /**
         * How much of the ANTLR message is kept. "expecting {...}" lists every token of a grammar
         * with two thousand of them, and the diagnostic has to fit a finding message and a table
         * cell; the head of it is what says which construct broke.
         */
        private static final int MESSAGE_LIMIT = 160;

        private String firstMessage;

        /**
         * The message goes out as ANTLR wrote it, in English. The position ANTLR reports is a
         * column of the collapsed text the grammar was handed, which is nowhere the reader can
         * look, and the message already quotes the input that broke.
         */
        @Override
        public void syntaxError(Recognizer<?, ?> recognizer, Object offendingSymbol, int line,
                int charPositionInLine, String msg, RecognitionException e) {
            if (firstMessage == null) {
                firstMessage = shorten(msg);
            }
        }

        private static String shorten(String message) {
            return message.length() <= MESSAGE_LIMIT ? message
                    : message.substring(0, MESSAGE_LIMIT) + " …";
        }
    }
}
