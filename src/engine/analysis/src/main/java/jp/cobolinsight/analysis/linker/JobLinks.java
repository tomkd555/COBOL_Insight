package jp.cobolinsight.analysis.linker;

import jp.cobolinsight.core.callgraph.CallGraphNode;
import jp.cobolinsight.core.callgraph.EdgeKind;
import jp.cobolinsight.core.callgraph.NodeKind;
import jp.cobolinsight.core.callgraph.Resolution;
import jp.cobolinsight.core.easytrieve.EasytrieveProgram;
import jp.cobolinsight.core.jcl.JclDataset;
import jp.cobolinsight.core.jcl.JclDdStatement;
import jp.cobolinsight.core.jcl.JclExecKind;
import jp.cobolinsight.core.jcl.JclJobModel;
import jp.cobolinsight.core.jcl.JclStep;
import jp.cobolinsight.core.jcl.JclUtilityFacts;
import jp.cobolinsight.core.jcl.JclUtilityFacts.DatasetAccess;
import jp.cobolinsight.core.semantic.CobolSemanticModel;
import jp.cobolinsight.core.semantic.FileAccess;
import jp.cobolinsight.core.semantic.FileDefinition;

import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

import static jp.cobolinsight.analysis.linker.CallGraphLinker.ACCESS_ATTRIBUTE;
import static jp.cobolinsight.analysis.linker.CallGraphLinker.JOB_ID_PREFIX;
import static jp.cobolinsight.analysis.linker.CallGraphLinker.STEP_ID_PREFIX;
import static jp.cobolinsight.analysis.linker.CallGraphLinker.UTILITY_ID_PREFIX;
import static jp.cobolinsight.analysis.linker.SystemPrograms.EXTERNAL_UTILITIES;

/** The job, step, program and data set edges the JCL states. */
final class JobLinks {

    private final LinkerInput input;
    private final LinkedGraph graph;
    private final Map<String, CobolSemanticModel> modelsByProgram;
    private final Map<String, EasytrieveProgram> easytrieveByProgram;

    JobLinks(LinkerInput input, LinkedGraph graph,
            Map<String, CobolSemanticModel> modelsByProgram,
            Map<String, EasytrieveProgram> easytrieveByProgram) {
        this.input = input;
        this.graph = graph;
        this.modelsByProgram = modelsByProgram;
        this.easytrieveByProgram = easytrieveByProgram;
    }

    /** DD names that designate a load library. Excluded from being the target of a dataset-reference edge. */
    private static final Set<String> LIBRARY_DD_NAMES = Set.of("STEPLIB", "JOBLIB");

    /**
     * Job, step, execution target and data set edges, with how the step uses each data set on the
     * edge as {@code access}.
     *
     * <p>Which access wins, where more than one applies: the FILE-CONTROL of the program that reads
     * the step's DD statements beats the step's own control cards and the DISP of the DD, because it
     * says what the program does rather than what the JCL allows. Where two DD statements of one
     * step, or a DD and a control card, name the same data set, reading through one and writing
     * through the other makes it {@code UPDATE}; any other pair keeps the access of the DD the
     * source writes first. Where two SELECT entries of the program name the same DD, the modes of
     * both are taken together before any of this.
     */
    void linkJobs() {
        for (JclJobModel job : input.jobs()) {
            String jobNodeId = JOB_ID_PREFIX + job.jobName();
            graph.putNode(new CallGraphNode(jobNodeId, NodeKind.JOB, job.jobName()));
            for (JclStep step : job.steps()) {
                if (step.execKind() != JclExecKind.PGM) {
                    // A PROC-invoking step itself is not made a node (the expanded PGM step carries the substance)
                    continue;
                }
                String stepNodeId = STEP_ID_PREFIX + job.jobName() + "." + step.name();
                graph.putNode(new CallGraphNode(stepNodeId, NodeKind.STEP, step.name()));
                graph.addEdge(jobNodeId, stepNodeId, EdgeKind.EXECUTION, Resolution.CONSTANT,
                        step.position().line());
                graph.addEdge(stepNodeId, executionTargetNode(step.target()), EdgeKind.EXECUTION,
                        Resolution.CONSTANT, step.position().line());
                Map<String, String> ddNamesOfProgram = ddAccessByDdName(step);
                for (JclDdStatement dd : step.ddStatements()) {
                    if (LIBRARY_DD_NAMES.contains(dd.ddName().toUpperCase(Locale.ROOT))) {
                        continue;
                    }
                    datasetOf(dd).ifPresent(dsn -> graph.addEdge(stepNodeId, graph.datasetNode(dsn),
                            EdgeKind.REFERENCE, Resolution.CONSTANT, dd.position().line(),
                            accessAttribute(accessOf(dd, step, ddNamesOfProgram))));
                }
                step.utility().ifPresent(facts -> linkUtilityFacts(step, stepNodeId, facts));
            }
        }
    }

    /** What a DSN written as a referback begins with, before anything resolves it. */
    private static final String REFERBACK_PREFIX = "*.";

    /**
     * The data set a DD names, member and relative generation written back the way the DSN
     * parameter spells them, so the node keeps the name a reader would search the JCL for. A
     * referback resolves to the data set the referenced DD names.
     *
     * <p>Empty where the DD names no data set the job can point at. A referback the job could not
     * resolve is one of those: the DD it names is written nowhere, so the text stays {@code
     * *.step.dd} and there is no data set behind it. Making a node of that text would put a data
     * set in the graph that no one can find, and join every step whose referback missed in the same
     * way to it. The DD keeps the text in JCL_DD, which records what the JCL states.
     */
    private static Optional<String> datasetOf(JclDdStatement dd) {
        return datasetTextOf(dd).filter(text -> !text.startsWith(REFERBACK_PREFIX));
    }

    private static Optional<String> datasetTextOf(JclDdStatement dd) {
        if (dd.dataset().isEmpty()) {
            return dd.datasetName();
        }
        JclDataset dataset = dd.dataset().orElseThrow();
        if (dataset.member().isPresent()) {
            return Optional.of(dataset.name() + "(" + dataset.member().orElseThrow() + ")");
        }
        return Optional.of(dataset.gdgRelative()
                .map(generation -> dataset.name() + "("
                        + (generation > 0 ? "+" + generation : String.valueOf(generation)) + ")")
                .orElseGet(dataset::name));
    }

    /**
     * DD name (uppercased) to the access the program reading the step's DD statements makes of it.
     * That is the step's own EXEC target as a rule; for a launcher step it is the one program a
     * {@code RUN PROGRAM} card names, since the launcher itself reads none of the DDs. A step whose
     * cards run several programs falls back to the DISP, because which of them reads which DD is
     * not stated anywhere.
     */
    private Map<String, String> ddAccessByDdName(JclStep step) {
        Map<String, String> own = ddNamesOfProgram(step.target());
        if (!own.isEmpty()) {
            return own;
        }
        List<JclUtilityFacts.ProgramRun> runs =
                step.utility().map(JclUtilityFacts::programRuns).orElseGet(List::of);
        return runs.size() == 1 ? ddNamesOfProgram(runs.get(0).program()) : Map.of();
    }

    /**
     * DD name (uppercased) to the access one program makes of it, from its FILE-CONTROL. Two SELECT
     * entries may name the same DD, so the modes of every entry naming it are taken together.
     */
    private Map<String, String> ddNamesOfProgram(String target) {
        CobolSemanticModel model = modelsByProgram.get(target.toUpperCase(Locale.ROOT));
        if (model == null) {
            // An Easytrieve member states the same thing through its FILE statements, whose
            // names are the DD names.
            EasytrieveProgram easytrieve =
                    easytrieveByProgram.get(target.toUpperCase(Locale.ROOT));
            return easytrieve == null ? Map.of() : new TreeMap<>(easytrieve.fileAccess());
        }
        Map<String, Set<FileAccess>> modesByDdName = new TreeMap<>();
        for (FileDefinition file : model.files()) {
            file.ddName().ifPresent(ddName -> modesByDdName
                    .computeIfAbsent(ddName.toUpperCase(Locale.ROOT),
                            key -> EnumSet.noneOf(FileAccess.class))
                    .addAll(file.accesses()));
        }
        Map<String, String> byDdName = new TreeMap<>();
        modesByDdName.forEach((ddName, modes) ->
                accessOf(modes).ifPresent(access -> byDdName.put(ddName, access)));
        return byDdName;
    }

    /**
     * What the OPEN modes of a file amount to: reading, writing, or both at once, which is what
     * I-O means and what opening the same file for input and for output comes to as well.
     */
    private static Optional<String> accessOf(Set<FileAccess> modes) {
        boolean writes = modes.contains(FileAccess.OUTPUT) || modes.contains(FileAccess.EXTEND);
        if (modes.contains(FileAccess.IO) || (writes && modes.contains(FileAccess.INPUT))) {
            return Optional.of(DatasetAccess.UPDATE.name());
        }
        if (writes) {
            return Optional.of(DatasetAccess.WRITE.name());
        }
        return modes.contains(FileAccess.INPUT)
                ? Optional.of(DatasetAccess.READ.name()) : Optional.empty();
    }

    /**
     * How the step uses one DD: what the program's FILE-CONTROL says, and failing that what the
     * step's own control cards and the DISP of the DD said (both already in {@code ddRoles}).
     */
    private static Optional<String> accessOf(JclDdStatement dd, JclStep step,
            Map<String, String> ddNamesOfProgram) {
        String ddName = dd.ddName().toUpperCase(Locale.ROOT);
        String fromProgram = ddNamesOfProgram.get(ddName);
        if (fromProgram != null) {
            return Optional.of(fromProgram);
        }
        return step.utility().map(facts -> facts.ddRoles().get(ddName))
                .map(DatasetAccess::name);
    }

    private static Map<String, String> accessAttribute(Optional<String> access) {
        return access.map(value -> Map.of(ACCESS_ATTRIBUTE, value)).orElseGet(Map::of);
    }

    /**
     * The edges the step's own control cards state: the program a TSO launcher runs, the plans and
     * packages a BIND names, and the data sets and Db2 tables a card names without a DD statement.
     */
    private void linkUtilityFacts(JclStep step, String stepNodeId, JclUtilityFacts facts) {
        int line = step.position().line();
        for (JclUtilityFacts.ProgramRun run : facts.programRuns()) {
            Map<String, String> attributes = new TreeMap<>();
            attributes.put("launcher", step.target().toUpperCase(Locale.ROOT));
            run.plan().ifPresent(plan -> attributes.put("plan", plan));
            if (!run.environment().isEmpty()) {
                attributes.put("environment", run.environment());
            }
            run.psb().ifPresent(psb -> attributes.put("psb", psb));
            // The card may name a utility (DSNTEP2 under IKJEFT01) as readily as an
            // application, and it is the same kind of target an EXEC PGM= names.
            String programNode = executionTargetNode(run.program());
            graph.addEdge(stepNodeId, programNode, EdgeKind.EXECUTION, Resolution.CONSTANT, line,
                    attributes);
            // The PSB is what the region starts the program with: the step names it, and it is
            // through it that the program reaches its databases.
            run.psb().ifPresent(psb -> {
                String psbNode = graph.psbNode(psb);
                graph.addEdge(stepNodeId, psbNode, EdgeKind.REFERENCE, Resolution.CONSTANT, line);
                graph.addEdge(programNode, psbNode, EdgeKind.REFERENCE, Resolution.CONSTANT, line);
            });
        }
        for (JclUtilityFacts.BindRequest bind : facts.binds()) {
            Map<String, String> attributes = Map.of(
                    "bind", bind.kind().endsWith("PACKAGE") ? "PACKAGE" : "PLAN",
                    "plan", bind.name());
            for (String member : bind.members()) {
                graph.addEdge(stepNodeId, graph.ensureProgramNode(member.toUpperCase(Locale.ROOT)),
                        EdgeKind.REFERENCE, Resolution.CONSTANT, line, attributes);
            }
        }
        for (JclUtilityFacts.DatasetUse use : facts.datasetUses()) {
            graph.addEdge(stepNodeId, graph.datasetNode(use.dataset()), EdgeKind.REFERENCE,
                    Resolution.CONSTANT, line, Map.of(ACCESS_ATTRIBUTE, use.access().name()));
        }
        for (JclUtilityFacts.TableUse use : facts.tableUses()) {
            graph.addEdge(stepNodeId, graph.db2TableNode(use.table()), EdgeKind.REFERENCE,
                    Resolution.CONSTANT, line, Map.of(ACCESS_ATTRIBUTE, use.access().name()));
        }
    }

    /** Ensures a node for the EXEC PGM= target name and returns its ID (a program or an external utility). */
    private String executionTargetNode(String target) {
        String name = target.toUpperCase(Locale.ROOT);
        if (EXTERNAL_UTILITIES.contains(name)) {
            String id = UTILITY_ID_PREFIX + name;
            graph.putNode(new CallGraphNode(id, NodeKind.EXTERNAL_UTILITY, name,
                    Map.of("utility", name)));
            return id;
        }
        return graph.ensureProgramNode(name);
    }
}
