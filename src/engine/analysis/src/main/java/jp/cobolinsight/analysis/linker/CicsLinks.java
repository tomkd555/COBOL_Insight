package jp.cobolinsight.analysis.linker;

import jp.cobolinsight.core.callgraph.CallGraphNode;
import jp.cobolinsight.core.callgraph.EdgeKind;
import jp.cobolinsight.core.callgraph.NodeKind;
import jp.cobolinsight.core.callgraph.Resolution;
import jp.cobolinsight.core.finding.Finding;
import jp.cobolinsight.core.finding.FindingLevel;
import jp.cobolinsight.core.jcl.JclJobModel;
import jp.cobolinsight.core.jcl.JclStep;
import jp.cobolinsight.core.jcl.JclUtilityFacts;
import jp.cobolinsight.core.semantic.CobolSemanticModel;
import jp.cobolinsight.core.semantic.EmbeddedBlockKind;
import jp.cobolinsight.core.semantic.EmbeddedBlock;
import jp.cobolinsight.core.source.SourceRange;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static jp.cobolinsight.analysis.linker.MoveConstants.collectMoveConstants;
import static jp.cobolinsight.analysis.linker.MoveConstants.dataItemNames;
import static jp.cobolinsight.analysis.linker.MoveConstants.resolveCicsOperand;
import static jp.cobolinsight.analysis.linker.LinkedGraph.programId;
import static jp.cobolinsight.analysis.linker.CallGraphLinker.BMS_MAP_ID_PREFIX;
import static jp.cobolinsight.analysis.linker.CallGraphLinker.TRANSACTION_ID_PREFIX;
import static jp.cobolinsight.analysis.linker.CallGraphLinker.TRANSACTION_UNRESOLVED_RULE_ID;

/** The CICS transfers, transactions and maps the programs name, and the transactions the jobs define. */
final class CicsLinks {

    private final LinkerInput input;
    private final LinkedGraph graph;
    private final Set<String> knownMapsets;
    private final Map<String, String> programByTransaction;

    CicsLinks(LinkerInput input, LinkedGraph graph, Set<String> knownMapsets,
            Map<String, String> programByTransaction) {
        this.input = input;
        this.graph = graph;
        this.knownMapsets = knownMapsets;
        this.programByTransaction = programByTransaction;
    }

    /** Transaction IDs encountered, with the representative range (first occurrence) used for finding locations. */
    private final Map<String, SourceRange> transactionRanges = new TreeMap<>();

    /**
     * Transaction to program, from the DEFINE TRANSACTION commands of the DFHCSDUP steps: the CICS
     * system definition says which program a transaction starts. Each defined transaction gets its
     * node and its edge to the program here, whether or not a program of the walk names it.
     */
    Map<String, String> resourceDefinedTransactions() {
        Map<String, String> defined = new TreeMap<>();
        for (JclJobModel job : input.jobs()) {
            for (JclStep step : job.steps()) {
                step.utility().ifPresent(facts -> {
                    for (JclUtilityFacts.ResourceDefinition definition
                            : facts.resourceDefinitions()) {
                        String program = definition.attributes().get("PROGRAM");
                        if (definition.type().startsWith("TRANS") && program != null
                                && !program.isBlank()) {
                            defined.putIfAbsent(definition.name(),
                                    program.toUpperCase(Locale.ROOT));
                        }
                    }
                });
            }
        }
        return defined;
    }

    void linkCics() {
        for (CobolSemanticModel model : input.cobolModels()) {
            String callerId = programId(model.programId().toUpperCase(Locale.ROOT));
            Map<String, Set<String>> constantsByVariable = collectMoveConstants(model);
            Set<String> dataNames = dataItemNames(model);
            for (EmbeddedBlock block : model.embeddedBlocks()) {
                switch (block.kind()) {
                    case CICS_XCTL, CICS_LINK -> {
                        String target = block.operands().get("PROGRAM");
                        if (target != null) {
                            // LINK returns to the caller, so it is a call; XCTL hands control over
                            EdgeKind kind = block.kind() == EmbeddedBlockKind.CICS_LINK
                                    ? EdgeKind.CALL : EdgeKind.TRANSACTION_TRANSITION;
                            for (String resolved
                                    : resolveCicsOperand(target, dataNames, constantsByVariable)) {
                                graph.addEdge(callerId,
                                        graph.ensureProgramNode(resolved.toUpperCase(Locale.ROOT)),
                                        kind, Resolution.CONSTANT,
                                        block.range().start().line());
                            }
                        }
                    }
                    case CICS_START, CICS_RETURN_TRANSID -> {
                        String operand = block.operands().get("TRANSID");
                        if (operand != null) {
                            for (String transId
                                    : resolveCicsOperand(operand, dataNames, constantsByVariable)) {
                                String id = TRANSACTION_ID_PREFIX + transId;
                                graph.putNode(new CallGraphNode(id, NodeKind.TRANSACTION, transId));
                                graph.addEdge(callerId, id, EdgeKind.TRANSACTION_TRANSITION,
                                        Resolution.CONSTANT, block.range().start().line());
                                transactionRanges.putIfAbsent(transId, block.range());
                            }
                        }
                    }
                    case CICS_SEND_MAP, CICS_RECEIVE_MAP -> {
                        String map = block.operands().get("MAP");
                        if (map != null) {
                            String mapset = block.operands().get("MAPSET");
                            String qualified = mapset != null ? mapset + "." + map : map;
                            String id = BMS_MAP_ID_PREFIX + qualified;
                            // The mapset was analysed but has no such map: R031's case, marked on the node
                            boolean undefined = mapset != null && !graph.containsNode(id)
                                    && knownMapsets.contains(mapset.toUpperCase(Locale.ROOT));
                            graph.putNode(new CallGraphNode(id, NodeKind.BMS_MAP, qualified,
                                    undefined ? Map.of("undefined", "true") : Map.of()));
                            graph.addEdge(callerId, id, EdgeKind.MAP_REFERENCE, Resolution.CONSTANT,
                                    block.range().start().line());
                        }
                    }
                    case SQL -> {
                        // An SQL block is handled by the Db2 table reference logic (linkDb2Tables)
                    }
                }
            }
        }
    }

    /** Resolves each transaction ID encountered to a program via the definition table, and draws a resolution edge. */
    void resolveTransactions() {
        // A transaction the system definition names is an entry point of the estate even when no
        // program of the walk starts it: a terminal does.
        resourceDefinedTransactions().forEach((transId, program) -> {
            if (!transactionRanges.containsKey(transId)) {
                String id = TRANSACTION_ID_PREFIX + transId;
                graph.putNode(new CallGraphNode(id, NodeKind.TRANSACTION, transId));
                graph.addEdge(id, graph.ensureProgramNode(programByTransaction.get(transId)),
                        EdgeKind.TRANSACTION_TRANSITION, Resolution.CONSTANT);
            }
        });
        for (Map.Entry<String, SourceRange> entry : transactionRanges.entrySet()) {
            String transId = entry.getKey();
            String programName = programByTransaction.get(transId);
            if (programName == null) {
                graph.addFinding(Finding.of(TRANSACTION_UNRESOLVED_RULE_ID, FindingLevel.NOTE,
                        "トランザクションID " + transId + " をプログラムへ解決できない(定義表に無い)",
                        entry.getValue().start()));
                continue;
            }
            graph.addEdge(TRANSACTION_ID_PREFIX + transId,
                    graph.ensureProgramNode(programName.toUpperCase(Locale.ROOT)),
                    EdgeKind.TRANSACTION_TRANSITION, Resolution.CONSTANT);
        }
    }
}
