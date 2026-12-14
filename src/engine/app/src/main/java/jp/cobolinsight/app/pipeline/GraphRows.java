package jp.cobolinsight.app.pipeline;

import jp.cobolinsight.analysis.linker.CallGraphLinker;
import jp.cobolinsight.analysis.linker.LinkResult;
import jp.cobolinsight.app.persistence.model.CallEdgeRecord;
import jp.cobolinsight.app.persistence.model.FindingRecord;
import jp.cobolinsight.app.persistence.model.NodeRecord;
import jp.cobolinsight.core.callgraph.CallGraphEdge;
import jp.cobolinsight.core.callgraph.CallGraphNode;
import jp.cobolinsight.core.callgraph.NodeKind;
import jp.cobolinsight.core.finding.Finding;
import jp.cobolinsight.core.source.AssetKind;
import jp.cobolinsight.app.persistence.PersistenceDao;

import java.nio.file.InvalidPathException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static jp.cobolinsight.app.pipeline.DetailJson.attributesJson;
import static jp.cobolinsight.app.pipeline.Persist.GRAPH_ID_BASE;

/** The call graph layer of the project file: the linker's nodes, edges and findings. */
final class GraphRows {

    private final PersistRows rows;
    private final SourceSet set;
    private final PersistenceDao dao;
    private final Map<String, Long> idByRel;

    GraphRows(PersistRows rows) {
        this.rows = rows;
        this.set = rows.set();
        this.dao = rows.dao();
        this.idByRel = rows.idByRel();
    }

    /**
     * Wipes the graph layer (ids at or above {@link Persist#GRAPH_ID_BASE}) and writes it again. Program
     * and job nodes reuse the NODE row whose id equals their SOURCE.id; every other node is
     * numbered from the base in graph node order, which keeps the numbering deterministic.
     */
    void writeCallGraph() {
        LinkResult result = set.artifact(LinkResult.class).orElse(null);
        if (result == null) {
            return;
        }
        dao.deleteFindingsIdAtLeast(GRAPH_ID_BASE);
        dao.deleteCallEdgesIdAtLeast(GRAPH_ID_BASE);
        dao.deleteNodesIdAtLeast(GRAPH_ID_BASE);

        Map<String, Long> numericByGraphNodeId =
                writeGraphNodes(result.graph().nodes(), sourceBackedNodeIds(result));
        writeGraphEdges(result, numericByGraphNodeId);
        writeLinkerFindings(result.findings());
    }

    /** Graph node id to SOURCE.id, for the nodes that reuse a NODE row the scan already wrote. */
    private Map<String, Long> sourceBackedNodeIds(LinkResult result) {
        Map<String, Long> programSourceIdByName = new HashMap<>();
        set.programsByPath().forEach((relPath, model) -> programSourceIdByName
                .put(model.programId().toUpperCase(Locale.ROOT), idByRel.get(relPath)));
        // An Easytrieve member is a program under its member name; a COBOL program of the same
        // name keeps the row, as it keeps the node. An in-stream program has no row of its own.
        for (SourceUnit unit : set.unitsOf(AssetKind.EASYTRIEVE)) {
            set.easytrieveByPath().getOrDefault(unit.relPath(), List.of()).stream()
                    .filter(program -> !program.macroMember() && !program.inStream())
                    .forEach(program -> programSourceIdByName.putIfAbsent(
                            program.name().toUpperCase(Locale.ROOT), idByRel.get(unit.relPath())));
        }
        // Only the first job of a file can reuse its SOURCE row; the rest are graph-layer nodes.
        Map<String, Long> jobSourceIdByName = new HashMap<>();
        set.jobsByPath().forEach((relPath, jobs) -> {
            if (!jobs.isEmpty()) {
                jobSourceIdByName.putIfAbsent(jobs.get(0).jobName(), idByRel.get(relPath));
            }
        });
        // A PSB or a database generation of the walk is the node the graph names it by.
        Map<String, Long> psbSourceIdByName = new HashMap<>();
        set.psbsByPath().forEach((relPath, psbs) -> psbs.stream().findFirst().ifPresent(psb ->
                psbSourceIdByName.putIfAbsent(psb.name().toUpperCase(Locale.ROOT),
                        idByRel.get(relPath))));
        Map<String, Long> dbdSourceIdByName = new HashMap<>();
        set.dbdsByPath().forEach((relPath, dbds) -> dbds.stream().findFirst().ifPresent(dbd ->
                dbdSourceIdByName.putIfAbsent(dbd.name().toUpperCase(Locale.ROOT),
                        idByRel.get(relPath))));
        Map<String, Long> sourceBackedByGraphNodeId = new HashMap<>();
        for (CallGraphNode node : result.graph().nodes()) {
            Long sourceBacked = switch (node.kind()) {
                // Only a node of the program space may reuse a program's row. A routine an SQL
                // script defines is typed PROGRAM as well, and one named like a COBOL program would
                // otherwise take that program's row and its calls with it.
                case PROGRAM -> node.id().startsWith(CallGraphLinker.PROGRAM_ID_PREFIX)
                        ? programSourceIdByName.get(node.label()) : null;
                case JOB -> jobSourceIdByName.get(node.label());
                case IMS_PSB -> psbSourceIdByName.get(node.label().toUpperCase(Locale.ROOT));
                case IMS_DATABASE -> dbdSourceIdByName.get(node.label().toUpperCase(Locale.ROOT));
                case UNANALYZABLE -> idByRel.get(node.attributes().get("path"));
                default -> null;
            };
            if (sourceBacked != null) {
                sourceBackedByGraphNodeId.put(node.id(), sourceBacked);
            }
        }
        return sourceBackedByGraphNodeId;
    }

    /**
     * Numbers the nodes with no source of their own from {@link Persist#GRAPH_ID_BASE} upward, and returns
     * the numeric id of every graph node.
     *
     * <p>An unanalysable asset keeps its own NODE row and only changes type: leaving the type the
     * walk gave it (PROGRAM, say) would make it indistinguishable from an asset that was read.
     */
    private Map<String, Long> writeGraphNodes(List<CallGraphNode> nodes,
            Map<String, Long> sourceBackedByGraphNodeId) {
        Map<String, Long> numericByGraphNodeId = new HashMap<>();
        long nodeId = GRAPH_ID_BASE;
        for (CallGraphNode node : nodes) {
            Long sourceBacked = sourceBackedByGraphNodeId.get(node.id());
            if (sourceBacked != null) {
                numericByGraphNodeId.put(node.id(), sourceBacked);
                if (node.kind() == NodeKind.UNANALYZABLE) {
                    rows.upsertNode(new NodeRecord(sourceBacked, node.kind().name(), node.label()));
                }
            } else {
                numericByGraphNodeId.put(node.id(), nodeId);
                dao.insertNode(new NodeRecord(nodeId, node.kind().name(), node.label()));
                nodeId++;
            }
        }
        return numericByGraphNodeId;
    }

    /**
     * Writes every edge with an id running in edge order. A dynamic CALL edge carries the names of
     * the variables that name its target, in lexicographic order. Row order follows the edges; the
     * order of the original (JCL step order, statement order) is what {@code seq} carries.
     */
    private void writeGraphEdges(LinkResult result, Map<String, Long> numericByGraphNodeId) {
        long edgeId = GRAPH_ID_BASE;
        for (CallGraphEdge edge : result.graph().edges()) {
            Set<String> variables = result.dynamicCallVariables().get(edge);
            dao.insertCallEdge(new CallEdgeRecord(edgeId++,
                    numericByGraphNodeId.get(edge.fromId()), numericByGraphNodeId.get(edge.toId()),
                    edge.kind().name(), edge.resolution().name(),
                    variables == null ? null : String.join(",", variables),
                    edge.seq(), edge.line(), edge.attributes().get("access"),
                    attributesJson(edge.attributes())));
        }
    }

    /**
     * Writes the linker's findings — its record of how each call was resolved — with ids running
     * from {@link Persist#GRAPH_ID_BASE}. Invariant: a scan finding's id ({@code SOURCE.id × ID_STRIDE +
     * sequence}) stays clear of that base while SOURCE.id is below 1,000,000.
     */
    private void writeLinkerFindings(List<Finding> findings) {
        // A finding's file is the program the call stands in, unless the call was copied in: a
        // statement taken from a COPY member carries the member's own path. Every unit of the walk
        // is a candidate, so such a finding is filed against the member instead of being dropped.
        Map<String, Long> sourceIdByFile = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (SourceUnit unit : set.units()) {
            sourceIdByFile.put(Paths.normalisedKey(unit.absPath().toString()),
                    idByRel.get(unit.relPath()));
        }
        set.programsByPath().forEach((relPath, model) ->
                sourceIdByFile.put(Paths.normalisedKey(model.sourceFile()), idByRel.get(relPath)));
        long findingId = GRAPH_ID_BASE;
        for (Finding finding : findings) {
            Long sourceId = sourceIdOf(sourceIdByFile, finding.location().file());
            if (sourceId == null) {
                // aislop-ignore-next-line ai-slop/console-leftover -- user-facing warning written to stderr by the CLI
                System.err.println("警告: linker finding の対象の原始プログラムを特定できないため保存しません: "
                        + finding.location().file() + " (" + finding.ruleId() + ")");
                continue;
            }
            dao.insertFinding(new FindingRecord(findingId++, finding.ruleId(),
                    finding.level().name(), sourceId, finding.location().line(),
                    finding.location().column(), finding.message()));
        }
    }

    /** The SOURCE.id of the file a finding names, or null when the walk never saw that file. */
    private static Long sourceIdOf(Map<String, Long> sourceIdByFile, String file) {
        try {
            return sourceIdByFile.get(Paths.normalisedKey(file));
        } catch (InvalidPathException e) {
            return null;
        }
    }
}
