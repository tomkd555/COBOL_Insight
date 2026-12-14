package jp.cobolinsight.analysis.linker;

import jp.cobolinsight.core.callgraph.CallGraphNode;
import jp.cobolinsight.core.callgraph.EdgeKind;
import jp.cobolinsight.core.callgraph.NodeKind;
import jp.cobolinsight.core.callgraph.Resolution;
import jp.cobolinsight.core.sql.SqlRoutineDefinition;
import jp.cobolinsight.core.sql.SqlStatementKind;
import jp.cobolinsight.core.sql.SqlStatementModel;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static jp.cobolinsight.analysis.linker.CallGraphLinker.ACCESS_ATTRIBUTE;
import static jp.cobolinsight.analysis.linker.CallGraphLinker.SQL_ROUTINE_ID_PREFIX;

/** What the SQL scripts declare and what the programs' SQL statements reach. */
final class SqlLinks {

    private final LinkerInput input;
    private final LinkedGraph graph;

    SqlLinks(LinkerInput input, LinkedGraph graph) {
        this.input = input;
        this.graph = graph;
    }

    /** The routines the SQL scripts define, by their name without the schema qualifier, uppercased. */
    private final Set<String> knownRoutines = new TreeSet<>();

    /**
     * What an SQL script contributes. A {@code CREATE TABLE} names a table, so its Db2 table node
     * carries which script declares it and, where the grammar read the declaration in full, how many
     * columns it holds. A procedure, function or trigger runs statements, so it becomes a node of its
     * own with a reference edge to every table its body touches and the CRUD letters of that access
     * on the edge. Every other statement of a script — the DML a SPUFI member runs, a GRANT, a
     * COMMENT — contributes no edge: nothing runs it but the person who submitted the member.
     *
     * <p>A routine keeps its own id space. A routine and a COBOL program may carry one name without
     * being one thing, and two scripts may declare the same routine; sharing the program space would
     * merge the first pair and collapse the second, and the graph would show a call reaching a
     * program that never had that code.
     */
    void linkSqlScripts() {
        Map<String, List<SqlRoutineDefinition>> byName = new TreeMap<>();
        for (SqlRoutineDefinition routine : input.sqlRoutines()) {
            byName.computeIfAbsent(routine.unqualifiedName().toUpperCase(Locale.ROOT),
                    key -> new ArrayList<>()).add(routine);
        }
        byName.forEach((name, routines) -> {
            Set<String> definers = new LinkedHashSet<>();
            routines.forEach(routine -> definers.add(routine.definedIn()));
            knownRoutines.add(name);
            graph.putNode(new CallGraphNode(sqlRoutineId(name), NodeKind.PROGRAM, name,
                    Map.of("sqlProcedure", "true", "definedIn", String.join(",", definers))));
        });
        for (Map.Entry<String, List<SqlStatementModel>> script
                : new TreeMap<>(input.sqlStatementsByScript()).entrySet()) {
            for (SqlStatementModel statement : script.getValue()) {
                if (statement.kind() != SqlStatementKind.DDL) {
                    continue;
                }
                statement.declaredTable()
                        .ifPresent(table -> graph.db2TableNode(table,
                                declarationAttributes(script.getKey(), statement)));
            }
        }
        for (SqlRoutineDefinition routine : input.sqlRoutines()) {
            String callerId = sqlRoutineId(routine.unqualifiedName().toUpperCase(Locale.ROOT));
            Map<String, String> lettersByTable = accessLetters(routine.body());
            for (SqlStatementModel statement : routine.body()) {
                for (String table : statement.referencedTables()) {
                    String letters = lettersByTable.get(table.toUpperCase(Locale.ROOT));
                    graph.addEdge(callerId, graph.db2TableNode(table), EdgeKind.REFERENCE,
                            Resolution.CONSTANT, statement.range().start().line(),
                            letters == null ? Map.of() : Map.of(ACCESS_ATTRIBUTE, letters));
                }
            }
        }
    }

    /** What a declaration says about its table: which script holds it, and its column count. */
    private static Map<String, String> declarationAttributes(String script,
            SqlStatementModel statement) {
        Map<String, String> attributes = new TreeMap<>();
        attributes.put("definedIn", script);
        if (!statement.declaredColumns().isEmpty()) {
            // A declaration the grammar refused names its table and no column, and a count of zero
            // would read as a table declared without columns rather than as one nobody counted.
            attributes.put("columns", String.valueOf(statement.declaredColumns().size()));
        }
        return attributes;
    }

    private static String sqlRoutineId(String name) {
        return SQL_ROUTINE_ID_PREFIX + name;
    }

    /**
     * The node a CALL's target names: the routine a script of this walk defines, matched on its name
     * without the schema qualifier, because a CALL and a CREATE PROCEDURE routinely disagree about
     * the qualifier while naming the same routine. A target no script defines is a program, as it has
     * always been.
     */
    private String calledProcedureNode(String procedure) {
        String unqualified = procedure.substring(procedure.lastIndexOf('.') + 1)
                .toUpperCase(Locale.ROOT);
        return knownRoutines.contains(unqualified) ? sqlRoutineId(unqualified)
                : graph.ensureProgramNode(procedure.toUpperCase(Locale.ROOT));
    }

    void linkDb2Tables() {
        for (Map.Entry<String, List<SqlStatementModel>> entry
                : new TreeMap<>(input.sqlStatementsByProgramId()).entrySet()) {
            String callerId = graph.ensureProgramNode(entry.getKey().toUpperCase(Locale.ROOT));
            Map<String, String> lettersByTable = accessLetters(entry.getValue());
            for (SqlStatementModel statement : entry.getValue()) {
                for (String table : statement.referencedTables()) {
                    String letters = lettersByTable.get(table.toUpperCase(Locale.ROOT));
                    graph.addEdge(callerId, graph.db2TableNode(table), EdgeKind.REFERENCE,
                            Resolution.CONSTANT, statement.range().start().line(),
                            letters == null ? Map.of() : Map.of(ACCESS_ATTRIBUTE, letters));
                }
                // An SQL CALL runs a stored procedure, which is a program like any other callee.
                statement.procedureName().ifPresent(procedure -> graph.addEdge(callerId,
                        calledProcedureNode(procedure), EdgeKind.CALL,
                        Resolution.CONSTANT, statement.range().start().line(),
                        Map.of("sqlProcedure", "true")));
            }
        }
    }

    /** The order the CRUD letters of a table are written in, whatever order the statements read. */
    private static final String ACCESS_LETTERS = "RCUD";

    /**
     * Table (uppercased) to the letters every statement of one program accesses it with, R, C, U
     * and D in that order. A dynamic statement books its access under the table name {@code ?},
     * which no edge looks up; what it touches is persisted per statement in SQL_TABLE_USE alone.
     */
    private static Map<String, String> accessLetters(List<SqlStatementModel> statements) {
        Map<String, Set<Character>> byTable = new TreeMap<>();
        for (SqlStatementModel statement : statements) {
            statement.tableAccess().forEach((table, letters) -> {
                Set<Character> collected = byTable
                        .computeIfAbsent(table.toUpperCase(Locale.ROOT), k -> new TreeSet<>());
                for (char letter : letters.toCharArray()) {
                    collected.add(letter);
                }
            });
        }
        Map<String, String> ordered = new TreeMap<>();
        byTable.forEach((table, letters) -> {
            StringBuilder text = new StringBuilder();
            for (char letter : ACCESS_LETTERS.toCharArray()) {
                if (letters.contains(letter)) {
                    text.append(letter);
                }
            }
            if (text.length() > 0) {
                ordered.put(table, text.toString());
            }
        });
        return ordered;
    }
}
