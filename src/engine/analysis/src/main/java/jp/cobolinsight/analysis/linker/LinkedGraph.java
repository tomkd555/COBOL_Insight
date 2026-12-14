package jp.cobolinsight.analysis.linker;

import jp.cobolinsight.core.callgraph.CallGraph;
import jp.cobolinsight.core.callgraph.CallGraphEdge;
import jp.cobolinsight.core.callgraph.CallGraphNode;
import jp.cobolinsight.core.callgraph.EdgeKind;
import jp.cobolinsight.core.callgraph.NodeKind;
import jp.cobolinsight.core.callgraph.Resolution;
import jp.cobolinsight.core.finding.Finding;
import jp.cobolinsight.core.jcl.JclUtilityFacts.DatasetAccess;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static jp.cobolinsight.analysis.linker.CallGraphLinker.ACCESS_ATTRIBUTE;
import static jp.cobolinsight.analysis.linker.CallGraphLinker.DATASET_ID_PREFIX;
import static jp.cobolinsight.analysis.linker.CallGraphLinker.DB2_TABLE_ID_PREFIX;
import static jp.cobolinsight.analysis.linker.CallGraphLinker.IMS_DATABASE_ID_PREFIX;
import static jp.cobolinsight.analysis.linker.CallGraphLinker.IMS_PSB_ID_PREFIX;
import static jp.cobolinsight.analysis.linker.CallGraphLinker.JOB_ID_PREFIX;
import static jp.cobolinsight.analysis.linker.CallGraphLinker.PROGRAM_ID_PREFIX;

/** The call graph under construction: its nodes, its edges and the findings the linking records. */
final class LinkedGraph {

    private final boolean scoped;
    private final Map<String, CallGraphNode> nodes = new TreeMap<>();
    /**
     * The edges by their own identity, which ignores attributes. Keeping the stored edge reachable
     * is what lets a second edge between the same endpoints merge its attributes into the first
     * instead of being dropped whole.
     */
    private final Map<CallGraphEdge, CallGraphEdge> edges = new LinkedHashMap<>();
    private final List<Finding> findings = new ArrayList<>();
    private final Map<CallGraphEdge, Set<String>> dynamicCallVariables = new HashMap<>();
    private final Set<String> knownPrograms = new TreeSet<>();

    LinkedGraph(boolean scoped) {
        this.scoped = scoped;
    }

    /** Records a program this run analysed; false when the name was already known. */
    boolean addKnownProgram(String programName) {
        return knownPrograms.add(programName);
    }

    boolean isKnownProgram(String programName) {
        return knownPrograms.contains(programName);
    }

    boolean containsNode(String id) {
        return nodes.containsKey(id);
    }

    void addFinding(Finding finding) {
        findings.add(finding);
    }

    /** Notes the CALL variable a dynamic CALL edge was resolved from. */
    void addDynamicCallVariable(CallGraphEdge edge, String variable) {
        dynamicCallVariables.computeIfAbsent(edge, k -> new TreeSet<>()).add(variable);
    }

    /** The finished graph, with the findings in location order. */
    LinkResult result() {
        findings.sort(Comparator.comparing((Finding f) -> f.location().file())
                .thenComparingInt(f -> f.location().line())
                .thenComparingInt(f -> f.location().column())
                .thenComparing(Finding::ruleId)
                .thenComparing(Finding::message));
        return new LinkResult(new CallGraph(nodes.values(), numberBySourceOrder(edges.values())),
                findings, dynamicCallVariables);
    }

    /** Ensures a data set node and returns its ID. */
    String datasetNode(String dsn) {
        putNode(new CallGraphNode(DATASET_ID_PREFIX + dsn, NodeKind.DATASET, dsn));
        return DATASET_ID_PREFIX + dsn;
    }

    /** Ensures a program node and returns its ID. One without a semantic model is typed as an external program. */
    String ensureProgramNode(String programName) {
        String id = programId(programName);
        if (!nodes.containsKey(id)) {
            putNode(new CallGraphNode(id, NodeKind.PROGRAM, programName,
                    programAttributes(programName)));
        }
        return id;
    }

    /**
     * What a program node carries. A name this run analysed carries nothing; one it did not is
     * external. On a scoped run every external name carries {@code outsideScope} as well: the
     * scope left part of the COBOL unread, so nothing here can tell "nobody has this source" from
     * "this run was not asked for it", and a rule about unanalysed callees must not guess.
     */
    private Map<String, String> programAttributes(String programName) {
        if (knownPrograms.contains(programName)) {
            return Map.of();
        }
        return scoped
                ? Map.of("external", "true", "outsideScope", "true")
                : Map.of("external", "true");
    }

    static String programId(String programName) {
        return PROGRAM_ID_PREFIX + programName;
    }

    String psbNode(String psb) {
        String id = IMS_PSB_ID_PREFIX + psb.toUpperCase(Locale.ROOT);
        putNode(new CallGraphNode(id, NodeKind.IMS_PSB, psb.toUpperCase(Locale.ROOT),
                Map.of("external", "true")));
        return id;
    }

    String imsDatabaseNode(String dbdName) {
        String id = IMS_DATABASE_ID_PREFIX + dbdName.toUpperCase(Locale.ROOT);
        putNode(new CallGraphNode(id, NodeKind.IMS_DATABASE, dbdName.toUpperCase(Locale.ROOT),
                Map.of("external", "true")));
        return id;
    }

    /**
     * Ensures the node of one Db2 table and returns its id. The id is uppercased, so a declaration
     * and a reference that spell the schema differently meet on one node; the label keeps the
     * spelling the source wrote, and the first source to name the table decides it.
     */
    String db2TableNode(String table, Map<String, String> attributes) {
        String id = DB2_TABLE_ID_PREFIX + table.toUpperCase(Locale.ROOT);
        putNode(new CallGraphNode(id, NodeKind.DB2_TABLE, table, attributes));
        return id;
    }

    String db2TableNode(String table) {
        return db2TableNode(table, Map.of());
    }

    void putNode(CallGraphNode node) {
        nodes.putIfAbsent(node.id(), node);
    }

    CallGraphEdge addEdge(String fromId, String toId, EdgeKind kind,
            Resolution resolution) {
        return addEdge(fromId, toId, kind, resolution, null);
    }

    /**
     * Adds one edge and returns it. seq is left at 0 here, since {@link #numberBySourceOrder}
     * assigns it in bulk at the end. A previously seen edge is folded into one, keeping the
     * line from its first occurrence.
     */
    CallGraphEdge addEdge(String fromId, String toId, EdgeKind kind, Resolution resolution,
            Integer line) {
        return addEdge(fromId, toId, kind, resolution, line, Map.of());
    }

    /**
     * The same, with the auxiliary information the edge carries. An edge already seen keeps its
     * line and takes the new attributes into the ones it holds, so the second reason for the same
     * edge — a step binding one program as a plan and as a package, a data set a step reads through
     * one DD and writes through another — is not lost with the edge that carried it.
     */
    CallGraphEdge addEdge(String fromId, String toId, EdgeKind kind, Resolution resolution,
            Integer line, Map<String, String> attributes) {
        CallGraphEdge edge =
                new CallGraphEdge(fromId, toId, kind, resolution, 0, line, attributes);
        CallGraphEdge seen = edges.get(edge);
        if (seen == null) {
            edges.put(edge, edge);
            return edge;
        }
        if (attributes.isEmpty()) {
            return seen;
        }
        CallGraphEdge merged = new CallGraphEdge(seen.fromId(), seen.toId(), seen.kind(),
                seen.resolution(), seen.seq(), seen.line(),
                mergedAttributes(seen.attributes(), attributes));
        edges.put(merged, merged);
        return merged;
    }

    /** The attribute keys whose values accumulate rather than replace one another. */
    private static final Set<String> JOINED_ATTRIBUTES = Set.of("plan", "bind", "launcher");

    /**
     * The attributes of an edge once a second reason for it is known. A plan, a bind kind and a
     * launcher accumulate, in the order they were read; an access that is a read on one side and a
     * write on the other becomes an update; every other key keeps what it had.
     */
    private static Map<String, String> mergedAttributes(Map<String, String> kept,
            Map<String, String> added) {
        Map<String, String> merged = new TreeMap<>(kept);
        added.forEach((key, value) -> {
            String held = merged.get(key);
            if (held == null) {
                merged.put(key, value);
            } else if (JOINED_ATTRIBUTES.contains(key)) {
                merged.put(key, joinedDistinct(held, value));
            } else if (ACCESS_ATTRIBUTE.equals(key)) {
                merged.put(key, combinedAccess(held, value));
            }
        });
        return merged;
    }

    private static String joinedDistinct(String kept, String added) {
        Set<String> values = new LinkedHashSet<>(List.of(kept.split(",")));
        values.addAll(List.of(added.split(",")));
        return String.join(",", values);
    }

    /**
     * Reading a data set through one DD of a step and writing it through another is an update of it,
     * and so is any pair one side of which is already an update — an update read beside an update
     * written is still an update. Any other pair keeps the access the source states first, because
     * nothing says the two describe the same use: a step that deletes a data set through a control
     * card and reads it through a DD stays a delete.
     */
    private static String combinedAccess(String kept, String added) {
        String update = DatasetAccess.UPDATE.name();
        if (update.equals(kept) || update.equals(added)) {
            return update;
        }
        boolean read = DatasetAccess.READ.name().equals(kept)
                || DatasetAccess.READ.name().equals(added);
        boolean write = DatasetAccess.WRITE.name().equals(kept)
                || DatasetAccess.WRITE.name().equals(added);
        return read && write ? update : kept;
    }

    /**
     * For each caller node, renumbers seq from 1 in source order (ascending by the call site's
     * line, with an edge whose line is unknown placed after those). The logic that adds edges
     * is split across JCL, CALL, EXEC CICS, and Db2 tables, so left in add order the edges from
     * the same caller would not appear in source order (CICS's XCTL would come after a CALL on
     * a later line). A job's edges keep their add order instead: its steps are added in
     * execution order, and a step expanded from a PROC carries the PROC member's line, which
     * says nothing about its place in the job.
     *
     * <p>The ordering of rows (the set's iteration order) is left unchanged, in add order. That
     * order does not reach persistence: {@link CallGraph} re-sorts the edges by (fromId, toId,
     * kind, resolution) and row IDs follow that sort. Only seq carries the source order.
     */
    private static Set<CallGraphEdge> numberBySourceOrder(Collection<CallGraphEdge> edges) {
        Map<String, List<CallGraphEdge>> byFrom = new LinkedHashMap<>();
        for (CallGraphEdge edge : edges) {
            byFrom.computeIfAbsent(edge.fromId(), k -> new ArrayList<>()).add(edge);
        }
        Map<CallGraphEdge, Integer> seqByEdge = new HashMap<>();
        for (Map.Entry<String, List<CallGraphEdge>> entry : byFrom.entrySet()) {
            List<CallGraphEdge> group = entry.getValue();
            if (!entry.getKey().startsWith(JOB_ID_PREFIX)) {
                group.sort(Comparator.comparing(CallGraphEdge::line,
                        Comparator.nullsLast(Comparator.naturalOrder())));
            }
            int seq = 0;
            for (CallGraphEdge edge : group) {
                seqByEdge.put(edge, ++seq);
            }
        }
        Set<CallGraphEdge> numbered = new LinkedHashSet<>();
        for (CallGraphEdge edge : edges) {
            numbered.add(new CallGraphEdge(edge.fromId(), edge.toId(), edge.kind(),
                    edge.resolution(), seqByEdge.get(edge), edge.line(), edge.attributes()));
        }
        return numbered;
    }
}
