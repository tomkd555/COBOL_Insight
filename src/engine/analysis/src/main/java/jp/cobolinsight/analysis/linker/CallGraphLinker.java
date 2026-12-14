package jp.cobolinsight.analysis.linker;

import jp.cobolinsight.core.bms.BmsMap;
import jp.cobolinsight.core.bms.BmsMapset;
import jp.cobolinsight.core.callgraph.CallGraph;
import jp.cobolinsight.core.callgraph.CallGraphEdge;
import jp.cobolinsight.core.callgraph.CallGraphNode;
import jp.cobolinsight.core.callgraph.EdgeKind;
import jp.cobolinsight.core.callgraph.NodeKind;
import jp.cobolinsight.core.callgraph.Resolution;
import jp.cobolinsight.core.easytrieve.EasytrieveFile;
import jp.cobolinsight.core.easytrieve.EasytrieveProgram;
import jp.cobolinsight.core.finding.Finding;
import jp.cobolinsight.core.finding.FindingLevel;
import jp.cobolinsight.core.ims.ImsDbd;
import jp.cobolinsight.core.ims.ImsPsb;
import jp.cobolinsight.core.jcl.JclUtilityFacts.DatasetAccess;
import jp.cobolinsight.core.semantic.CallKind;
import jp.cobolinsight.core.semantic.CallRelation;
import jp.cobolinsight.core.semantic.CobolSemanticModel;
import jp.cobolinsight.core.semantic.Procedure;
import jp.cobolinsight.core.semantic.SimpleStatement;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static jp.cobolinsight.analysis.linker.SystemPrograms.SYSTEM_SERVICES;
import static jp.cobolinsight.analysis.linker.MoveConstants.QUOTED_LITERAL;
import static jp.cobolinsight.analysis.linker.MoveConstants.collectMoveConstants;
import static jp.cobolinsight.analysis.linker.LinkedGraph.programId;

/**
 * Integrates the call graph. Builds a single {@link CallGraph} by matching JCL (EXEC PGM=) to
 * COBOL (PROGRAM-ID), resolving static CALLs, resolving dynamic CALLs by constant propagation
 * (MOVE constant -> CALL variable), typing unresolved nodes and external-utility nodes,
 * creating EXEC CICS transaction-transition edges and map-reference edges, resolving
 * transaction ID -> program via the transaction definition table, and taking in what an SQL script
 * declares (a table with its column count, a procedure, function or trigger as a program of its
 * own). Node IDs are determined deterministically as strings with a kind-specific prefix.
 */
public final class CallGraphLinker {

    /** Rule ID that records the resolution basis (constant-derived) when a dynamic CALL is resolved by constant propagation. */
    public static final String DYNAMIC_CALL_RESOLVED_RULE_ID = "callgraph-dynamic-call";
    /** Rule ID that records that a dynamic CALL could not be resolved. */
    public static final String DYNAMIC_CALL_UNRESOLVED_RULE_ID = "callgraph-dynamic-call-unresolved";
    /** Rule ID that records that a transaction ID could not be resolved to a program. */
    public static final String TRANSACTION_UNRESOLVED_RULE_ID = "callgraph-transaction-unresolved";

    /**
     * The middleware or runtime that owns a CALL target, empty for an application program: IMS for
     * {@code CBLTDLI}, MQ for {@code MQGET}, LE for {@code CEEDAYS} and so on.
     */
    public static Optional<String> systemServiceOf(String target) {
        String name = target.toUpperCase(Locale.ROOT);
        String owner = SYSTEM_SERVICES.get(name);
        if (owner != null) {
            return Optional.of(owner);
        }
        for (Map.Entry<String, String> entry : SYSTEM_SERVICES.entrySet()) {
            String key = entry.getKey();
            if (key.endsWith("*") && name.startsWith(key.substring(0, key.length() - 1))) {
                return Optional.of(entry.getValue());
            }
        }
        return Optional.empty();
    }

    // Kind-specific prefixes for node IDs
    /** Node id prefix for a program. Public so persistence can tell a program node from any other. */
    public static final String PROGRAM_ID_PREFIX = "program:";
    /** Node id prefix for a routine an SQL script defines, kept clear of the program space. */
    public static final String SQL_ROUTINE_ID_PREFIX = "sqlroutine:";
    static final String JOB_ID_PREFIX = "job:";
    static final String STEP_ID_PREFIX = "step:";
    static final String DATASET_ID_PREFIX = "dataset:";
    static final String UTILITY_ID_PREFIX = "utility:";
    static final String UNRESOLVED_ID_PREFIX = "unresolved:";
    static final String TRANSACTION_ID_PREFIX = "transaction:";
    static final String BMS_MAP_ID_PREFIX = "bmsmap:";
    static final String DB2_TABLE_ID_PREFIX = "db2:";
    static final String SERVICE_ID_PREFIX = "service:";
    static final String IMS_PSB_ID_PREFIX = "imspsb:";
    static final String IMS_DATABASE_ID_PREFIX = "imsdb:";
    static final String MQ_QUEUE_ID_PREFIX = "mqqueue:";

    /** {@code MOVE x TO …OBJECTNAME}: the queue name put into an MQ object descriptor. */
    private static final Pattern MQ_OBJECT_NAME = Pattern.compile(
            "^MOVE\\s+(\\S+)\\s+TO\\s+\\S*OBJECTNAME\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern MQ_OPEN_CALL = Pattern.compile(
            "^CALL\\s+['\"]MQ(OPEN|PUT1)['\"]", Pattern.CASE_INSENSITIVE);

    private final LinkerInput input;
    private final LinkedGraph graph;
    /** The analysed programs by PROGRAM-ID (uppercased), for the FILE-CONTROL entries of a step. */
    private final Map<String, CobolSemanticModel> modelsByProgram = new TreeMap<>();
    /** Mapset names whose BMS source was analysed; a map missing from one of them is marked undefined. */
    private final Set<String> knownMapsets = new TreeSet<>();
    /** The Easytrieve members by name (uppercased), for the files a step running one allocates. */
    private final Map<String, EasytrieveProgram> easytrieveByProgram = new TreeMap<>();
    /** Transaction to program, from the definition table and the DFHCSDUP steps of the jobs. */
    private final Map<String, String> programByTransaction = new TreeMap<>();
    private final SqlLinks sql;
    private final CicsLinks cics;
    private final JobLinks jobs;

    private CallGraphLinker(LinkerInput input) {
        this.input = input;
        this.graph = new LinkedGraph(input.scoped());
        this.sql = new SqlLinks(input, graph);
        this.cics = new CicsLinks(input, graph, knownMapsets, programByTransaction);
        this.jobs = new JobLinks(input, graph, modelsByProgram, easytrieveByProgram);
    }

    public static LinkResult link(LinkerInput input) {
        return new CallGraphLinker(input).build();
    }

    private LinkResult build() {
        for (CobolSemanticModel model : input.cobolModels()) {
            // Create the entity node using the same ID-generation rule (uppercasing) as the callee side (EXEC PGM=, CALL, XCTL, etc.)
            String programName = model.programId().toUpperCase(Locale.ROOT);
            graph.addKnownProgram(programName);
            modelsByProgram.putIfAbsent(programName, model);
            graph.putNode(new CallGraphNode(programId(programName), NodeKind.PROGRAM, programName));
        }
        for (BmsMapset mapset : input.mapsets()) {
            knownMapsets.add(mapset.name().toUpperCase(Locale.ROOT));
            for (BmsMap map : mapset.maps()) {
                String qualified = mapset.name() + "." + map.name();
                graph.putNode(new CallGraphNode(BMS_MAP_ID_PREFIX + qualified, NodeKind.BMS_MAP,
                        qualified));
            }
        }
        for (EasytrieveProgram program : input.middleware().easytrievePrograms()) {
            if (program.macroMember() || program.inStream()) {
                // A macro is part of the programs that invoke it, and an in-stream program is part
                // of its step: neither is something a job could execute by name.
                continue;
            }
            String programName = program.name().toUpperCase(Locale.ROOT);
            if (graph.addKnownProgram(programName)) {
                easytrieveByProgram.put(programName, program);
                graph.putNode(new CallGraphNode(programId(programName), NodeKind.PROGRAM, programName,
                        Map.of("language", "EASYTRIEVE")));
            }
        }
        programByTransaction.putAll(cics.resourceDefinedTransactions());
        // The definition table is the site's own statement, so it has the last word.
        programByTransaction.putAll(input.programByTransactionId());
        // Before the rest: a node keeps the attributes of whoever created it, and what a script
        // declares about a table or a routine is more than any reference to it says.
        sql.linkSqlScripts();
        linkIms();
        jobs.linkJobs();
        linkCalls();
        linkEasytrieve();
        cics.linkCics();
        linkMq();
        cics.resolveTransactions();
        sql.linkDb2Tables();
        return graph.result();
    }

    /** The attribute key that says how the origin of an edge uses its target. */
    static final String ACCESS_ATTRIBUTE = "access";

    private void linkCalls() {
        for (CobolSemanticModel model : input.cobolModels()) {
            Map<String, Set<String>> constantsByVariable = collectMoveConstants(model);
            String callerId = programId(model.programId().toUpperCase(Locale.ROOT));
            for (CallRelation call : model.calls()) {
                if (call.kind() == CallKind.STATIC) {
                    graph.addEdge(callerId, callTargetNode(call.target()),
                            EdgeKind.CALL, Resolution.CONSTANT, call.range().start().line());
                    continue;
                }
                String variable = call.target();
                Set<String> candidates = constantsByVariable
                        .getOrDefault(variable.toUpperCase(Locale.ROOT), Set.of());
                if (candidates.isEmpty()) {
                    String unresolvedId = UNRESOLVED_ID_PREFIX + model.programId() + "." + variable;
                    graph.putNode(new CallGraphNode(unresolvedId, NodeKind.UNRESOLVED, variable,
                            Map.of("variable", variable)));
                    graph.addEdge(callerId, unresolvedId, EdgeKind.CALL, Resolution.UNRESOLVED,
                            call.range().start().line());
                    graph.addFinding(Finding.of(DYNAMIC_CALL_UNRESOLVED_RULE_ID, FindingLevel.NOTE,
                            "動的CALL(変数 " + variable + ")の呼出先を定数伝播で解決できない(未解決)",
                            call.range().start()));
                    continue;
                }
                for (String candidate : candidates) {
                    CallGraphEdge edge = graph.addEdge(callerId,
                            callTargetNode(candidate), EdgeKind.CALL,
                            Resolution.CONSTANT, call.range().start().line());
                    graph.addDynamicCallVariable(edge, variable);
                    graph.addFinding(Finding.of(DYNAMIC_CALL_RESOLVED_RULE_ID, FindingLevel.NOTE,
                            "動的CALL(変数 " + variable + ")を定数伝播で解決した"
                                    + "(定数由来。候補は分岐・実行順序を考慮しない全MOVE定数と VALUE 句): "
                                    + model.programId() + " -> " + candidate,
                            call.range().start()));
                }
            }
        }
    }

    /**
     * The node a CALL's target names: the program, or, for an entry point of IMS, MQ, Db2, CICS or
     * the language run-time, a node for the service. Such an entry point is no program of the
     * estate, and typing it as one would have every DL/I and MQI call read as a missing source.
     * A name the walk holds a program of is that program, whatever the name looks like.
     */
    private String callTargetNode(String target) {
        String name = target.toUpperCase(Locale.ROOT);
        Optional<String> owner =
                graph.isKnownProgram(name) ? Optional.empty() : systemServiceOf(name);
        if (owner.isEmpty()) {
            return graph.ensureProgramNode(name);
        }
        String id = SERVICE_ID_PREFIX + name;
        graph.putNode(new CallGraphNode(id, NodeKind.EXTERNAL_UTILITY, name,
                Map.of("utility", name, "service", owner.get())));
        return id;
    }

    private void linkEasytrieve() {
        easytrieveByProgram.forEach((programName, program) -> {
            String callerId = programId(programName);
            for (EasytrieveProgram.Call call : program.calls()) {
                if (call.literal()) {
                    graph.addEdge(callerId, callTargetNode(call.target()), EdgeKind.CALL,
                            Resolution.CONSTANT, call.position().line());
                }
            }
            for (EasytrieveFile file : program.files()) {
                for (String table : file.tables()) {
                    graph.addEdge(callerId, graph.db2TableNode(table), EdgeKind.REFERENCE,
                            Resolution.CONSTANT, file.position().line(),
                            Map.of(ACCESS_ATTRIBUTE, "R"));
                }
            }
        });
    }

    /**
     * A node for every PSB and every database the generations describe, and a reference edge from
     * each PSB to the databases its PCBs name, with whether the processing options let the program
     * change the database on the edge.
     */
    private void linkIms() {
        for (ImsDbd dbd : input.middleware().imsDbds()) {
            Map<String, String> attributes = new TreeMap<>();
            if (!dbd.access().isEmpty()) {
                attributes.put("organisation", dbd.access());
            }
            attributes.put("segments", String.valueOf(dbd.segments().size()));
            graph.putNode(new CallGraphNode(IMS_DATABASE_ID_PREFIX + dbd.name().toUpperCase(Locale.ROOT),
                    NodeKind.IMS_DATABASE, dbd.name(), attributes));
        }
        for (ImsPsb psb : input.middleware().imsPsbs()) {
            String psbId = IMS_PSB_ID_PREFIX + psb.name().toUpperCase(Locale.ROOT);
            graph.putNode(new CallGraphNode(psbId, NodeKind.IMS_PSB, psb.name(),
                    psb.language().isEmpty() ? Map.of() : Map.of("language", psb.language())));
            for (ImsPsb.Pcb pcb : psb.pcbs()) {
                pcb.dbdName().ifPresent(dbdName -> graph.addEdge(psbId, graph.imsDatabaseNode(dbdName),
                        EdgeKind.REFERENCE, Resolution.CONSTANT, pcb.position().line(),
                        Map.of(ACCESS_ATTRIBUTE, pcb.updates()
                                ? DatasetAccess.UPDATE.name() : DatasetAccess.READ.name())));
            }
        }
    }

    /**
     * A reference edge from a program that opens a queue to the queue, for every name the program
     * moves into the object descriptor: a literal, or a data item whose constant values the MOVE
     * and VALUE clauses of the program give. A name that reaches the descriptor from outside the
     * program is not something the source states, and no node is made for it.
     */
    private void linkMq() {
        for (CobolSemanticModel model : input.cobolModels()) {
            List<SimpleStatement> moves = new ArrayList<>();
            boolean[] opens = {false};
            for (Procedure procedure : model.procedures()) {
                jp.cobolinsight.core.semantic.Statements.walk(procedure.statements(), statement -> {
                    if (!(statement instanceof SimpleStatement simple)) {
                        return;
                    }
                    String text = simple.text().strip();
                    if (MQ_OPEN_CALL.matcher(text).find()) {
                        opens[0] = true;
                    } else if (MQ_OBJECT_NAME.matcher(text).find()) {
                        moves.add(simple);
                    }
                });
            }
            if (!opens[0] || moves.isEmpty()) {
                continue;
            }
            String callerId = programId(model.programId().toUpperCase(Locale.ROOT));
            Map<String, Set<String>> constantsByVariable = collectMoveConstants(model);
            for (SimpleStatement move : moves) {
                Matcher matcher = MQ_OBJECT_NAME.matcher(move.text().strip());
                if (!matcher.find()) {
                    continue;
                }
                String source = matcher.group(1);
                Matcher literal = QUOTED_LITERAL.matcher(source);
                Set<String> names = literal.matches()
                        ? Set.of(literal.group(1) != null ? literal.group(1) : literal.group(2))
                        : constantsByVariable.getOrDefault(source.toUpperCase(Locale.ROOT),
                                Set.of());
                for (String name : names) {
                    String queue = name.strip();
                    if (queue.isEmpty()) {
                        continue;
                    }
                    String id = MQ_QUEUE_ID_PREFIX + queue;
                    graph.putNode(new CallGraphNode(id, NodeKind.MQ_QUEUE, queue));
                    graph.addEdge(callerId, id, EdgeKind.REFERENCE, Resolution.CONSTANT,
                            move.range().start().line());
                }
            }
        }
    }

}
