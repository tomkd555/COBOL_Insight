package jp.cobolinsight.app.pipeline;

import jp.cobolinsight.app.persistence.IncrementalAnalysisPlanner;
import jp.cobolinsight.app.persistence.model.CallEdgeRecord;
import jp.cobolinsight.app.persistence.model.NodeRecord;
import jp.cobolinsight.app.persistence.model.ParagraphEdgeRecord;
import jp.cobolinsight.app.persistence.model.ParagraphRecord;
import jp.cobolinsight.app.persistence.model.ProgramRecord;
import jp.cobolinsight.core.semantic.CobolSemanticModel;
import jp.cobolinsight.core.semantic.Procedure;
import jp.cobolinsight.core.semantic.ProcedureMap;
import jp.cobolinsight.core.semantic.ProcedureNames;
import jp.cobolinsight.core.semantic.ProgramLines;
import jp.cobolinsight.core.source.AssetKind;
import jp.cobolinsight.core.source.CopyExpansionEntry;
import jp.cobolinsight.core.sql.SqlStatementModel;
import jp.cobolinsight.app.pipeline.ParagraphFlows.ParagraphFlow;
import jp.cobolinsight.app.persistence.PersistenceDao;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static jp.cobolinsight.app.pipeline.ParagraphFlows.collectFlows;
import static jp.cobolinsight.app.pipeline.ParagraphFlows.fallsThrough;
import static jp.cobolinsight.app.pipeline.ParagraphFlows.paragraphIdAt;
import static jp.cobolinsight.app.pipeline.PersistRows.nodeTypeOf;
import static jp.cobolinsight.app.pipeline.Persist.ID_STRIDE;

/** The COBOL rows of the project file: program nodes, paragraphs, paragraph flows, SQL and COPY edges. */
final class CobolRows {

    private final PersistRows rows;
    private final SourceSet set;
    private final PersistenceDao dao;
    private final Map<String, Long> idByRel;

    CobolRows(PersistRows rows) {
        this.rows = rows;
        this.set = rows.set();
        this.dao = rows.dao();
        this.idByRel = rows.idByRel();
    }

    void writeCobol(List<SourceUnit> targets) {
        // COPY resolution ignores case on Windows, so the file name lookup must too. The candidates
        // are whatever the walk called a copybook, not whatever carries a copybook extension.
        Map<String, Long> copybookIdByFileName = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (SourceUnit unit : set.unitsOf(AssetKind.COPYBOOK)) {
            copybookIdByFileName.put(unit.fileName(), idByRel.get(unit.relPath()));
        }
        for (SourceUnit unit : targets) {
            if (unit.kind() != AssetKind.COBOL || !set.decoded().containsKey(unit.relPath())) {
                continue;
            }
            long id = idByRel.get(unit.relPath());
            CobolSemanticModel model = set.programsByPath().get(unit.relPath());
            List<SqlStatementModel> statements =
                    set.sqlByPath().getOrDefault(unit.relPath(), List.of());
            if (model == null) {
                rows.upsertNode(new NodeRecord(id, nodeTypeOf(AssetKind.COBOL), unit.fileName()));
                rows.writeSqlStatements(id, null, statements);
                continue;
            }
            rows.upsertNode(new NodeRecord(id, nodeTypeOf(AssetKind.COBOL), model.programId()));
            dao.insertProgram(new ProgramRecord(id, id, model.programId()));
            // The PROGRAM row has to stand before an SQL statement may point at it.
            rows.writeSqlStatements(id, id, statements);
            // The rows give lines of the program's own file, which is the file the GUI opens.
            ProgramLines lines = new ProgramLines(model);
            List<Long> paragraphIds = new ArrayList<>();
            for (int i = 0; i < model.procedures().size(); i++) {
                Procedure procedure = model.procedures().get(i);
                long paragraphId = id * ID_STRIDE + (i + 1);
                dao.insertParagraph(new ParagraphRecord(paragraphId, id, procedure.name(),
                        procedure.kind().name(), procedure.sectionName().orElse(null),
                        lines.startOf(i), lines.endOf(i)));
                paragraphIds.add(paragraphId);
            }
            writeParagraphEdges(id, model, paragraphIds, lines);
            writeCopyEdges(id, model, copybookIdByFileName);
        }
    }

    /**
     * Writes the flow out of each paragraph. Paragraphs are taken in definition order; within
     * one, its PERFORM, GO TO, ALTER, EXEC CICS HANDLE, CALL and EXEC CICS LINK/XCTL flows in
     * source order, then the fall-through into the next paragraph. {@code PERFORM … THRU}
     * contributes a single edge to the entry paragraph that records the THRU name as written —
     * the fall-through edges already lead from there to the THRU target. Its THRU paragraph is
     * the procedure the THRU name resolves to, set where that procedure is the target or one
     * after it; a section THRU end names the section's own row. The THRU name is stored the way
     * the target's name is, without the section that qualifies it. A PERFORM or GO TO whose
     * target name matches no paragraph keeps the name and leaves the id empty; a CALL or XCTL
     * leaves the program and never has one.
     *
     * <p>A flow belongs to the paragraph whose own statements hold it. Matching on the paragraph
     * name instead would attach a PERFORM to every paragraph sharing that name, and matching on
     * line ranges would attach a paragraph's PERFORMs to its section too, or miss those a COPY
     * member brings in with another file's lines.
     */
    private void writeParagraphEdges(long sourceId, CobolSemanticModel model,
            List<Long> paragraphIds, ProgramLines lines) {
        List<Procedure> procedures = model.procedures();
        // A name resolves the way the control flow graph resolves it: see ProcedureNames.
        ProcedureNames names = new ProcedureNames(procedures);
        // A PERFORM relation belongs to the statement the control flow graph gives it to.
        ProcedureMap procedureMap = new ProcedureMap(model);
        long edgeId = 0;
        for (int i = 0; i < procedures.size(); i++) {
            Procedure procedure = procedures.get(i);
            Optional<String> section = ProcedureNames.sectionOf(procedure);
            // Statement order as collected; the lines of a COPY member's statements are another
            // file's, so they say nothing about the order here.
            List<ParagraphFlow> flows = new ArrayList<>();
            collectFlows(procedure.statements(), procedureMap, lines, flows);
            int seq = 0;
            for (ParagraphFlow flow : flows) {
                boolean leavesProgram = "CALL".equals(flow.kind()) || "XCTL".equals(flow.kind());
                int target = leavesProgram ? -1
                        : names.indexOf(flow.toName(), flow.toSection(), section);
                Long toParagraph = paragraphIdAt(paragraphIds, target);
                int thru = flow.thruName() == null || target < 0 ? -1
                        : names.indexOf(flow.thruName(), flow.thruSection(), section);
                Long thruParagraph = thru >= target ? paragraphIdAt(paragraphIds, thru) : null;
                dao.insertParagraphEdge(new ParagraphEdgeRecord(sourceId * ID_STRIDE + (++edgeId),
                        sourceId, paragraphIds.get(i), toParagraph, flow.toName(), thruParagraph,
                        flow.thruName(), flow.kind(), flow.line(), ++seq));
            }
            if (i + 1 < procedures.size() && fallsThrough(procedure)) {
                // The next paragraph is known by its position, whatever else shares its name.
                dao.insertParagraphEdge(new ParagraphEdgeRecord(sourceId * ID_STRIDE + (++edgeId),
                        sourceId, paragraphIds.get(i), paragraphIds.get(i + 1),
                        procedures.get(i + 1).name(), null, null, "FALLTHROUGH", null, ++seq));
            }
        }
    }

    private void writeCopyEdges(long programSourceId, CobolSemanticModel model,
            Map<String, Long> copybookIdByFileName) {
        Set<Long> copybookIds = new TreeSet<>();
        for (CopyExpansionEntry entry : model.copyExpansions()) {
            Path copybook = Path.of(entry.copybookPath()).getFileName();
            Long copybookId = copybook == null ? null
                    : copybookIdByFileName.get(copybook.toString());
            if (copybookId != null) {
                copybookIds.add(copybookId);
            }
        }
        long edgeSeq = 0;
        for (long copybookId : copybookIds) {
            dao.insertCallEdge(new CallEdgeRecord(programSourceId * ID_STRIDE + (++edgeSeq),
                    copybookId, programSourceId, IncrementalAnalysisPlanner.COPY_EDGE_KIND,
                    null, null));
        }
    }
}
