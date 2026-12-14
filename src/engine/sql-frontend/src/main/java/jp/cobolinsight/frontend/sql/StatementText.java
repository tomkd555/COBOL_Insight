package jp.cobolinsight.frontend.sql;

import jp.cobolinsight.core.sql.SqlStatementKind;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** What the text of a statement says when the grammar refused it: its kind, its tables and its cursor. */
final class StatementText {

    private StatementText() {
    }

    /**
     * An SQL identifier, schema qualification included. The same character class as
     * {@code rules/sql/Db2Schema}: Db2 allows # $ @ inside a name, a cursor takes the name of the
     * COBOL data item that declares it, so a hyphen counts, and a Japanese name is ordinary in
     * the field. The two are not one constant because {@code rules} does not compile against
     * this module.
     */
    private static final String NAME_CHARACTER = "[\\p{L}\\p{N}$#@_-]";

    static final String NAME =
            "\\p{L}" + NAME_CHARACTER + "*(?:\\." + NAME_CHARACTER + "+)*";

    /** A table reference may also be a delimited identifier, which takes anything but a quote. */
    private static final String TABLE_NAME = "(?:" + NAME + "|\"[^\"]+\")";

    /**
     * The correlation name a table may carry, with or without its AS. Only where a comma follows
     * it, because a word standing after the last table of a list is as likely to be the keyword
     * that ends the clause: swallowing it would eat the JOIN of {@code FROM T1 JOIN T2} and lose
     * the table behind it.
     */
    private static final String CORRELATION = "(?:\\s+(?:AS\\s+)?" + NAME + ")?";

    /**
     * One table reference or a comma-separated list of them, as {@code FROM A, B} writes it, each
     * of them with the correlation the older z/OS join style gives it ({@code FROM A X, B Y}).
     */
    private static final String TABLE_LIST =
            TABLE_NAME + "(?:" + CORRELATION + "\\s*,\\s*" + TABLE_NAME + ")*";

    private static final Pattern FIRST_WORD = Pattern.compile("^\\s*([A-Za-z]+)");

    private static final Pattern TABLE_REFERENCE = Pattern.compile(
            "(?i)\\b(?:FROM|JOIN|INTO|UPDATE|MERGE\\s+INTO|LOCK\\s+TABLE"
                    + "|TRUNCATE(?:\\s+TABLE)?|USING)\\s+(" + TABLE_LIST + ")");

    private static final Pattern DECLARED_TABLE =
            Pattern.compile("(?i)\\bDECLARE\\s+(" + NAME + ")\\s+TABLE\\b");

    /**
     * A word a keyword scan can capture where a table or cursor name was expected. OF, WITH, SET,
     * WHERE, DESCRIPTOR and USING are the ones that follow a keyword the scan looks for:
     * {@code FOR UPDATE OF COL} would otherwise book OF as a table, {@code FOR UPDATE WITH RS}
     * WITH. NAMES, LABELS, ANY and BOTH stand where a DESCRIBE writes {@code USING NAMES}, which
     * is the one other place a USING is followed by a word rather than by a table.
     */
    private static final Set<String> RESERVED = Set.of("SELECT", "TABLE", "VALUES", "CURRENT",
            "CURSOR", "FIRST", "NEXT", "PRIOR", "LAST", "BEFORE", "AFTER", "ABSOLUTE", "RELATIVE",
            "ROWSET", "CONTINUE", "OF", "WITH", "SET", "WHERE", "DESCRIPTOR", "USING",
            "ROW", "ROWS", "ONLY", "NAMES", "LABELS", "ANY", "BOTH");

    /**
     * A FETCH down to the cursor it names. Whatever positioning stands between the two —
     * {@code NEXT}, {@code ROWSET}, an {@code ABSOLUTE 5} — belongs to the statement, not to the
     * name, and {@code FETCH NEXT FROM CSR} names a cursor where the table scan would read a
     * table. The anchor is what keeps the {@code FETCH FIRST 10 ROWS ONLY} of a query out of it:
     * a cursor FETCH is a statement of its own and stands at the front.
     */
    private static final String FETCH_HEAD = "^\\s*FETCH\\s+(?:(?:NEXT|PRIOR|FIRST|LAST|CURRENT"
            + "|ABSOLUTE|RELATIVE|ROWSET|[+-]?\\d+)\\s+)*(?:FROM\\s+)?(" + NAME + ")";

    private static final Pattern FETCH_CURSOR = Pattern.compile("(?i)" + FETCH_HEAD);

    private static final Pattern CURSOR_REFERENCE = Pattern.compile("(?i)"
            + "\\bDECLARE\\s+(" + NAME + ")\\s+(?:(?:NO\\s+SCROLL|SCROLL|ASENSITIVE|INSENSITIVE"
            + "|SENSITIVE|STATIC|DYNAMIC)\\s+)*CURSOR\\b"
            + "|\\bOPEN\\s+(" + NAME + ")"
            + "|" + FETCH_HEAD
            + "|\\bCLOSE\\s+(" + NAME + ")"
            + "|\\bALLOCATE\\s+(" + NAME + ")\\s+CURSOR\\b"
            + "|\\bWHERE\\s+CURRENT\\s+OF\\s+(" + NAME + ")");

    private static final Pattern POSITIONED_CURSOR =
            Pattern.compile("(?i)\\bWHERE\\s+CURRENT\\s+OF\\s+(" + NAME + ")");

    /** The word of a DECLARE that says which one it is; a column called CURSOR_ID is not it. */
    private static final Pattern DECLARED_OBJECT =
            Pattern.compile("\\b(CURSOR|TABLE|STATEMENT|VARIABLE)\\b");

    /** The statement kind read off the leading keywords alone. */
    static SqlStatementKind kindOf(String text) {
        Matcher first = FIRST_WORD.matcher(text);
        if (!first.find()) {
            return SqlStatementKind.OTHER;
        }
        String upper = text.toUpperCase(Locale.ROOT);
        return switch (first.group(1).toUpperCase(Locale.ROOT)) {
            case "SELECT" -> selectsIntoHostVariables(upper)
                    ? SqlStatementKind.SELECT_INTO : SqlStatementKind.SELECT;
            case "INSERT" -> SqlStatementKind.INSERT;
            case "UPDATE" -> SqlStatementKind.UPDATE;
            case "DELETE" -> SqlStatementKind.DELETE;
            case "MERGE" -> SqlStatementKind.MERGE;
            case "DECLARE" -> declareKindOf(upper);
            case "OPEN" -> SqlStatementKind.OPEN;
            case "FETCH" -> SqlStatementKind.FETCH;
            case "CLOSE" -> SqlStatementKind.CLOSE;
            case "COMMIT" -> SqlStatementKind.COMMIT;
            case "ROLLBACK" -> SqlStatementKind.ROLLBACK;
            case "SAVEPOINT" -> SqlStatementKind.SAVEPOINT;
            case "RELEASE" -> upper.contains(" SAVEPOINT")
                    ? SqlStatementKind.RELEASE_SAVEPOINT : SqlStatementKind.OTHER;
            case "CALL" -> SqlStatementKind.CALL;
            case "LOCK" -> SqlStatementKind.LOCK_TABLE;
            case "SET" -> SqlStatementKind.SET;
            case "VALUES" -> upper.contains(" INTO ")
                    ? SqlStatementKind.VALUES_INTO : SqlStatementKind.OTHER;
            case "PREPARE" -> SqlStatementKind.PREPARE;
            case "EXECUTE" -> upper.startsWith("EXECUTE IMMEDIATE")
                    ? SqlStatementKind.EXECUTE_IMMEDIATE : SqlStatementKind.EXECUTE;
            case "DESCRIBE" -> SqlStatementKind.DESCRIBE;
            case "WHENEVER" -> SqlStatementKind.WHENEVER;
            case "INCLUDE" -> SqlStatementKind.INCLUDE;
            case "BEGIN" -> SqlStatementKind.BEGIN_DECLARE_SECTION;
            case "END" -> SqlStatementKind.END_DECLARE_SECTION;
            case "GET" -> SqlStatementKind.GET_DIAGNOSTICS;
            case "CONNECT" -> SqlStatementKind.CONNECT;
            case "TRUNCATE" -> SqlStatementKind.TRUNCATE;
            case "ALLOCATE" -> SqlStatementKind.ALLOCATE_CURSOR;
            case "ASSOCIATE" -> SqlStatementKind.ASSOCIATE_LOCATORS;
            case "CREATE", "ALTER", "DROP", "GRANT", "REVOKE", "COMMENT", "LABEL", "RENAME" ->
                    SqlStatementKind.DDL;
            default -> SqlStatementKind.OTHER;
        };
    }

    /**
     * Whether a SELECT reads its columns into host variables. Only an INTO standing before the
     * first FROM is that one: {@code SELECT ... FROM T WHERE K IN (SELECT ... INTO ...)} is not a
     * shape Db2 writes, but a scan of broken text meets an INTO behind the FROM often enough.
     */
    private static boolean selectsIntoHostVariables(String upper) {
        int into = upper.indexOf(" INTO ");
        if (into < 0) {
            return false;
        }
        int from = upper.indexOf(" FROM ");
        return from < 0 || into < from;
    }

    /**
     * Which DECLARE it is: the first of CURSOR, TABLE, STATEMENT and VARIABLE the text spells as a
     * word of its own. A column named CURSOR_ID in the list of a DECLARE TABLE is not that word,
     * which is why the match is anchored on both sides rather than searched for as a substring.
     */
    private static SqlStatementKind declareKindOf(String upper) {
        if (upper.contains("GLOBAL TEMPORARY TABLE")) {
            return SqlStatementKind.DDL;
        }
        Matcher declared = DECLARED_OBJECT.matcher(upper);
        if (!declared.find()) {
            return SqlStatementKind.OTHER;
        }
        return switch (declared.group(1)) {
            case "CURSOR" -> SqlStatementKind.DECLARE_CURSOR;
            case "TABLE" -> SqlStatementKind.DECLARE_TABLE;
            case "STATEMENT" -> SqlStatementKind.DECLARE_STATEMENT;
            default -> SqlStatementKind.DECLARE_VARIABLE;
        };
    }

    /**
     * The tables named after FROM, JOIN, INTO, UPDATE, MERGE INTO, USING, LOCK TABLE, TRUNCATE or
     * DECLARE .. TABLE. The cursor of a {@code FETCH ... FROM} is not one of them, so that FROM
     * is taken out of the text before the scan.
     */
    static List<String> tablesOf(MangledSql mangled, String text) {
        // One entry per place the text names a table, duplicates kept: an INSERT that reads the
        // table it writes has to reach tableAccess as two occurrences to earn both letters.
        List<String> names = new ArrayList<>();
        Matcher declared = DECLARED_TABLE.matcher(text);
        while (declared.find()) {
            names.add(mangled.restore(declared.group(1)));
        }
        Matcher referenced = TABLE_REFERENCE.matcher(FETCH_CURSOR.matcher(text).replaceFirst(""));
        while (referenced.find()) {
            for (String name : splitTableList(referenced.group(1))) {
                if (!isReserved(name)) {
                    names.add(mangled.restore(name));
                }
            }
        }
        return names;
    }

    /**
     * One table list split into its names, each without the correlation that may follow it. Only a
     * comma outside a delimited identifier separates two of them: {@code "A, B"} is one table whose
     * name holds a comma.
     */
    private static List<String> splitTableList(String list) {
        List<String> names = new ArrayList<>();
        boolean quoted = false;
        int start = 0;
        for (int i = 0; i < list.length(); i++) {
            char c = list.charAt(i);
            if (c == '"') {
                quoted = !quoted;
            } else if (c == ',' && !quoted) {
                names.add(withoutCorrelation(list.substring(start, i).trim()));
                start = i + 1;
            }
        }
        names.add(withoutCorrelation(list.substring(start).trim()));
        return names;
    }

    /**
     * One entry of a table list without its correlation name: {@code T1 A} and {@code T1 AS A} both
     * name T1. A delimited identifier holds blanks of its own, so the cut is looked for behind its
     * closing quote.
     */
    private static String withoutCorrelation(String entry) {
        int end = Math.max(0, entry.startsWith("\"") ? entry.indexOf('"', 1) + 1 : 0);
        while (end < entry.length() && !Character.isWhitespace(entry.charAt(end))) {
            end++;
        }
        return entry.substring(0, end);
    }

    /** The cursor a DECLARE, OPEN, FETCH, CLOSE, ALLOCATE or WHERE CURRENT OF names. */
    static String cursorNameOf(MangledSql mangled, String text) {
        Matcher m = CURSOR_REFERENCE.matcher(text);
        while (m.find()) {
            for (int group = 1; group <= m.groupCount(); group++) {
                String name = m.group(group);
                if (name != null && !isReserved(name)) {
                    return mangled.restore(name);
                }
            }
        }
        return null;
    }

    /** The cursor a positioned UPDATE or DELETE works through. */
    static String positionedCursorOf(MangledSql mangled, String text) {
        Matcher m = POSITIONED_CURSOR.matcher(text);
        return m.find() && !isReserved(m.group(1)) ? mangled.restore(m.group(1)) : null;
    }

    private static boolean isReserved(String name) {
        return RESERVED.contains(name.toUpperCase(Locale.ROOT));
    }
}
