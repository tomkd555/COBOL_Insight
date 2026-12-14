package jp.cobolinsight.app.pipeline;

import jp.cobolinsight.app.persistence.IncrementalAnalysisPlanner;
import jp.cobolinsight.app.persistence.model.CallEdgeRecord;
import jp.cobolinsight.app.persistence.model.JclDdRecord;
import jp.cobolinsight.app.persistence.model.JclStepRecord;
import jp.cobolinsight.app.persistence.model.NodeRecord;
import jp.cobolinsight.core.jcl.JclDdStatement;
import jp.cobolinsight.core.jcl.JclExecKind;
import jp.cobolinsight.core.jcl.JclJobModel;
import jp.cobolinsight.core.jcl.JclStep;
import jp.cobolinsight.core.jcl.JclUtilityFacts;
import jp.cobolinsight.core.semantic.CobolSemanticModel;
import jp.cobolinsight.core.source.AssetKind;
import jp.cobolinsight.app.persistence.PersistenceDao;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static jp.cobolinsight.app.pipeline.DetailJson.datasetTextOf;
import static jp.cobolinsight.app.pipeline.DetailJson.ddDetailJson;
import static jp.cobolinsight.app.pipeline.DetailJson.stepDetailJson;
import static jp.cobolinsight.app.pipeline.Persist.ID_STRIDE;
import static jp.cobolinsight.app.pipeline.PersistRows.nodeTypeOf;

/** The JCL rows of the project file: job nodes, steps, DD statements and member edges. */
final class JclRows {

    private final PersistRows rows;
    private final SourceSet set;
    private final PersistenceDao dao;
    private final Map<String, Long> idByRel;

    JclRows(PersistRows rows) {
        this.rows = rows;
        this.set = rows.set();
        this.dao = rows.dao();
        this.idByRel = rows.idByRel();
    }

    void writeJcl(List<SourceUnit> targets) {
        Map<String, Long> programIdByName = new HashMap<>();
        for (SourceUnit unit : set.unitsOf(AssetKind.COBOL)) {
            long id = idByRel.get(unit.relPath());
            CobolSemanticModel model = set.programsByPath().get(unit.relPath());
            if (model != null) {
                programIdByName.put(model.programId(), id);
            } else {
                dao.findProgram(id).ifPresent(p -> programIdByName.put(p.programIdName(), id));
            }
        }
        // A member is matched by the path the resolver handed the parser, so two directories
        // holding a member of the same name stay apart. A member from outside the asset folder
        // has no row here and contributes no edge.
        Map<String, Long> jclIdByPath = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (SourceUnit unit : set.unitsOf(AssetKind.JCL)) {
            jclIdByPath.put(Paths.normalisedKey(unit.absPath().toString()),
                    idByRel.get(unit.relPath()));
        }
        // Every JCL node first, then the edges: a member -> job edge needs the member's NODE row,
        // and the member may well be written after the job that expands it.
        for (SourceUnit unit : targets) {
            if (unit.kind() != AssetKind.JCL || !set.decoded().containsKey(unit.relPath())) {
                continue;
            }
            long id = idByRel.get(unit.relPath());
            List<JclJobModel> jobs = set.jobsByPath().getOrDefault(unit.relPath(), List.of());
            // The file has one row, so the first job names it; a second job of the same file is a
            // node of the graph layer, which Persist numbers from GRAPH_ID_BASE.
            rows.upsertNode(new NodeRecord(id, nodeTypeOf(AssetKind.JCL),
                    jobs.isEmpty() ? unit.fileName() : jobs.get(0).jobName()));
        }
        for (SourceUnit unit : targets) {
            if (unit.kind() != AssetKind.JCL || !set.decoded().containsKey(unit.relPath())) {
                continue;
            }
            long id = idByRel.get(unit.relPath());
            List<JclJobModel> jobs = set.jobsByPath().getOrDefault(unit.relPath(), List.of());
            Set<Long> executedPrograms = new TreeSet<>();
            Set<Long> expandedMembers = new TreeSet<>();
            for (JclJobModel job : jobs) {
                for (JclStep step : job.steps()) {
                    if (step.execKind() != JclExecKind.PGM) {
                        continue;
                    }
                    Long programSourceId = programIdByName.get(step.target());
                    if (programSourceId != null) {
                        executedPrograms.add(programSourceId);
                    }
                }
                for (String member : job.members()) {
                    Long memberId = jclIdByPath.get(Paths.normalisedKey(member));
                    if (memberId != null && memberId != id) {
                        expandedMembers.add(memberId);
                    }
                }
            }
            long edgeSeq = 0;
            for (long programSourceId : executedPrograms) {
                dao.insertCallEdge(new CallEdgeRecord(id * ID_STRIDE + (++edgeSeq), id,
                        programSourceId, IncrementalAnalysisPlanner.EXECUTION_EDGE_KIND,
                        null, null));
            }
            for (long memberId : expandedMembers) {
                dao.insertCallEdge(new CallEdgeRecord(id * ID_STRIDE + (++edgeSeq), memberId, id,
                        IncrementalAnalysisPlanner.INCLUDE_EDGE_KIND, null, null));
            }
            writeJclSteps(id, jobs);
        }
    }

    /**
     * The steps and DD statements of every job of one file, second and later jobs included, in the
     * order the file writes them. Both sequences run over the whole file, so a step of the second
     * job carries on where the first job's steps left off.
     *
     * <p>A DD's {@code access} is what the step's own control cards and the DISP of the DD state.
     * The refinement the executed program's FILE-CONTROL allows belongs to the call graph, where
     * the step is already tied to the program; a JCL row states what the JCL states.
     */
    private void writeJclSteps(long sourceId, List<JclJobModel> jobs) {
        long stepSeq = 0;
        long ddSeq = 0;
        for (JclJobModel job : jobs) {
            for (JclStep step : job.steps()) {
                long stepId = sourceId * ID_STRIDE + (++stepSeq);
                dao.insertJclStep(new JclStepRecord(stepId, sourceId, job.jobName(), (int) stepSeq,
                        step.name(), step.execKind().name(), step.target(),
                        step.procStepName().orElse(null), step.position().line(),
                        rows.fileOf(step.position().file()), stepDetailJson(step)));
                int ddSeqInStep = 0;
                for (JclDdStatement dd : step.ddStatements()) {
                    dao.insertJclDd(new JclDdRecord(sourceId * ID_STRIDE + (++ddSeq), stepId,
                            ++ddSeqInStep, dd.ddName(), datasetTextOf(dd),
                            step.utility().map(facts -> facts.ddRoles()
                                            .get(dd.ddName().toUpperCase(Locale.ROOT)))
                                    .map(JclUtilityFacts.DatasetAccess::name).orElse(null),
                            dd.position().line(), rows.fileOf(dd.position().file()),
                            ddDetailJson(dd)));
                }
            }
        }
    }
}
