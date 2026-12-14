package jp.cobolinsight.app.pipeline;

import jp.cobolinsight.app.persistence.IncrementalAnalysisPlanner;
import jp.cobolinsight.app.persistence.PersistenceDao;
import jp.cobolinsight.app.persistence.PersistenceDatabase;
import jp.cobolinsight.app.persistence.model.FindingRecord;
import jp.cobolinsight.app.persistence.model.NodeRecord;
import jp.cobolinsight.app.persistence.model.SourceRecord;
import jp.cobolinsight.core.bms.BmsMapset;
import jp.cobolinsight.core.finding.Finding;
import jp.cobolinsight.core.jcl.JclJobModel;
import jp.cobolinsight.core.semantic.CobolSemanticModel;
import jp.cobolinsight.core.source.AssetKind;
import jp.cobolinsight.core.source.CopyInlineExpansion;
import jp.cobolinsight.core.source.DecodedSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static jp.cobolinsight.app.pipeline.PersistRows.nodeTypeOf;

/**
 * Writes the run to SQLite. IDs are deterministic: SOURCE ids follow the lexicographic path order
 * and start at one, an existing database keeps the ids it already handed out, NODE.id equals
 * SOURCE.id, and a child row's id is derived as {@code SOURCE.id × 1,000,000 + sequence}.
 *
 * <p>Only sources whose content hash changed — or whose dependencies did — are rewritten. The rest
 * keep their rows, and their findings are counted from the database rather than inserted again.
 */
public final class Persist implements Step {

    /**
     * Step between derived ids of child rows (PARAGRAPH, FINDING, CALL_EDGE, JCL_STEP, JCL_DD,
     * SQL_STMT and the two SQL use tables).
     *
     * <p>Every one of those ids is {@code SOURCE.id × ID_STRIDE + sequence}, and the sequences of
     * one source overlap freely: each table numbers its own primary key, so a paragraph, a finding,
     * a JCL step and an SQL statement of the same source may all be id 1,000,001 without ever
     * meeting. What the stride keeps apart is the rows of different sources within one table, and
     * that holds as long as no source has more than a million rows in any single table.
     */
    static final long ID_STRIDE = 1_000_000L;

    /**
     * Lower bound for the call graph layer: nodes with no source of their own, graph edges, and
     * linker findings. The whole layer is wiped and rebuilt on every scan, so it has to sit clear
     * of the ids scan derives from SOURCE.id.
     *
     * <p>Invariant: SOURCE.id stays below {@code GRAPH_ID_BASE / ID_STRIDE} (= 1,000,000).
     * Above that, a child row's id would reach into the graph layer's range and be wiped with it.
     * {@link #apply(SourceSet)} refuses the scan rather than let a source cross it.
     */
    public static final long GRAPH_ID_BASE = 1_000_000_000_000L;

    /** What the scan did, once the writing is over. */
    public record Outcome(List<String> analyzed, List<String> skipped, List<String> removed,
            int findingCount, boolean hasError, boolean hasWarning) {

        public Outcome {
            analyzed = List.copyOf(analyzed);
            skipped = List.copyOf(skipped);
            removed = List.copyOf(removed);
        }
    }

    private SourceSet set;
    private PersistenceDao dao;
    private PersistRows rows;
    private final Map<String, Long> idByRel = new LinkedHashMap<>();
    private final Map<Long, Integer> findingSeqBySource = new HashMap<>();

    @Override
    public void apply(SourceSet s) {
        this.set = s;
        String root = Paths.rootOf(s.root());
        Map<String, String> hashByRel = new LinkedHashMap<>();
        Set<String> walkedPaths = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (SourceUnit unit : s.units()) {
            walkedPaths.add(Paths.normalisedKey(unit.absPath().toString()));
        }
        for (SourceUnit unit : s.units()) {
            byte[] bytes = s.bytes().get(unit.relPath());
            // The code page in use belongs in the hash. Changing --codepage does not change the
            // bytes, so a hash of the bytes alone would never ask for the decoding to be redone.
            hashByRel.put(unit.relPath(), Paths.sha256(bytes) + ":" + Decode.overrideOf(s, unit)
                    + externalMemberHash(s, unit, walkedPaths));
        }

        try (PersistenceDatabase database = PersistenceDatabase.open(s.options().databaseFile())) {
            dao = new PersistenceDao(database.connection());
            rows = new PersistRows(s, dao, idByRel, findingSeqBySource);
            Map<String, SourceRecord> existingByPath = new LinkedHashMap<>();
            for (SourceRecord source : dao.findSourcesByRoot(root)) {
                existingByPath.put(source.path(), source);
            }
            Set<String> currentPaths = new LinkedHashSet<>();
            s.units().forEach(unit -> currentPaths.add(unit.relPath()));
            List<String> removed = existingByPath.keySet().stream()
                    .filter(path -> !currentPaths.contains(path)).toList();

            Set<Long> reanalysisIds = reanalysisIds(s, existingByPath, hashByRel, removed);

            // IDs are unique across every asset folder, so rows of one folder never meet another's.
            long maxId = dao.maxSourceId();
            List<SourceUnit> targets = new ArrayList<>();
            List<String> skipped = new ArrayList<>();
            for (SourceUnit unit : s.units()) {
                SourceRecord existing = existingByPath.get(unit.relPath());
                long id = existing != null ? existing.id() : ++maxId;
                idByRel.put(unit.relPath(), id);
                // A source with no NODE row has not been analysed, however well its hash matches.
                // `translate` registers SOURCE rows just to satisfy the line map's foreign key.
                if (existing == null || reanalysisIds.contains(id) || dao.findNode(id).isEmpty()
                        || findingsDiffer(id, s.findingsOf(unit.relPath()).size())) {
                    targets.add(unit);
                } else {
                    skipped.add(unit.relPath());
                }
            }
            // The invariant on GRAPH_ID_BASE, checked before anything is written: past this point a
            // child row's id would land in the graph layer and be wiped with it on the next scan.
            if (maxId >= GRAPH_ID_BASE / ID_STRIDE) {
                throw new IllegalStateException("プロジェクトファイルに登録できる資産数の上限（"
                        + GRAPH_ID_BASE / ID_STRIDE + "件）に達しました。"
                        + "別のプロジェクトファイルへ取り込んでください");
            }

            dao.inTransaction(() -> {
                for (String path : removed) {
                    long id = existingByPath.get(path).id();
                    dao.deleteSourceCascade(id);
                    dao.deleteNode(id);
                }
                writeSources(root, targets, existingByPath, hashByRel);
                writeCopybookNodes(targets);
                new CobolRows(rows).writeCobol(targets);
                new JclRows(rows).writeJcl(targets);
                writeBms(targets);
                writeSqlScripts(targets);
                writeMiddleware(targets);
                new GraphRows(rows).writeCallGraph();
            });
            // The parse results go beside the project file once it holds the rows made from them,
            // with those of the other asset folders the project file still holds rows of.
            List<String> roots = dao.findSourceRoots();
            s.artifact(ParseCache.class).ifPresent(cache -> cache.save(roots));

            s.artifact(Outcome.class, outcome(targets, skipped, removed));
        }
    }

    /** The sources whose rows no longer match what they depend on, besides their own changes. */
    private Set<Long> reanalysisIds(SourceSet s, Map<String, SourceRecord> existingByPath,
            Map<String, String> hashByRel, List<String> removed) {
        IncrementalAnalysisPlanner planner = new IncrementalAnalysisPlanner(dao);
        Set<Long> reanalysisIds = new LinkedHashSet<>();
        // A dependant is found through the edges the last scan wrote, so a file that was not
        // there then has none. Adding a PROC or INCLUDE member therefore leaves the jobs that
        // name it on the analysis they already have, exactly as adding a copybook leaves the
        // programs that COPY it; the next change to the job itself picks the member up.
        for (SourceUnit unit : s.units()) {
            SourceRecord existing = existingByPath.get(unit.relPath());
            if (existing != null) {
                reanalysisIds.addAll(planner.determineReanalysisTargets(existing.id(),
                        hashByRel.get(unit.relPath())));
            }
        }
        // A source that vanished takes its dependants with it: a program whose copybook is gone
        // no longer matches the analysis on record.
        for (String path : removed) {
            reanalysisIds.addAll(planner.dependentsOf(existingByPath.get(path).id()));
        }
        return reanalysisIds;
    }

    /** The outcome of the scan: the findings of the written sources and those kept on file. */
    private Outcome outcome(List<SourceUnit> targets, List<String> skipped, List<String> removed) {
        int persistedFindings = 0;
        boolean hasError = false;
        boolean hasWarning = false;
        for (String path : skipped) {
            for (FindingRecord finding : dao.findFindingsBySource(idByRel.get(path))) {
                if (finding.id() >= GRAPH_ID_BASE) {
                    continue;
                }
                persistedFindings++;
                hasError |= "ERROR".equals(finding.level());
                hasWarning |= "WARNING".equals(finding.level());
            }
        }
        int freshFindings = 0;
        for (SourceUnit unit : targets) {
            freshFindings += rows.findingsOf(unit).size();
        }
        return new Outcome(targets.stream().map(SourceUnit::relPath).toList(), skipped, removed,
                freshFindings + persistedFindings, hasError, hasWarning);
    }

    /**
     * The digest of every PROC or INCLUDE member this JCL expanded, or every copybook this program
     * copied, from outside the asset folder; the empty string when there is none.
     *
     * <p>A member reached through {@code --proc-path} or a copybook reached through
     * {@code --copybook-path} has no SOURCE row and no hash of its own, so the planner never hears
     * of a change to it and every job or program that takes it in keeps the rows of its previous
     * content. Folding its digest into the asset's own content hash is what asks for the asset to
     * be written again, the way the code page override already does.
     */
    private static String externalMemberHash(SourceSet s, SourceUnit unit,
            Set<String> walkedPaths) {
        Set<String> members = new TreeSet<>();
        if (unit.kind() == AssetKind.JCL) {
            for (JclJobModel job : s.jobsByPath().getOrDefault(unit.relPath(), List.of())) {
                members.addAll(job.members());
            }
        }
        CobolSemanticModel model = unit.kind() == AssetKind.COBOL
                ? s.programsByPath().get(unit.relPath()) : null;
        if (model != null) {
            model.copyExpansions().forEach(entry -> members.add(entry.copybookPath()));
            for (CopyInlineExpansion expansion : model.copyInlineExpansions()) {
                members.add(expansion.copybookPath());
                expansion.lines().forEach(line -> line.copybookPath().ifPresent(members::add));
            }
        }
        Set<String> digests = new TreeSet<>();
        for (String member : members) {
            Path path;
            try {
                path = Path.of(member);
            } catch (InvalidPathException e) {
                continue;
            }
            if (walkedPaths.contains(Paths.normalisedKey(member))
                    || !Files.isRegularFile(path)) {
                continue;
            }
            try {
                digests.add(Paths.normalisedKey(member) + "="
                        + Paths.sha256(Files.readAllBytes(path)));
            } catch (IOException e) {
                // Parse has already told the user the member could not be read.
                continue;
            }
        }
        return digests.isEmpty() ? "" : ":" + String.join(",", digests);
    }

    /**
     * Whether the findings on file for {@code id} no longer match the number this run produced.
     *
     * <p>A pipeline finding may belong to a unit other than the one that brought it about: a
     * degraded EXEC SQL block standing in a copybook is filed against the copybook, though it is a
     * program copying the member that puts the block in the walk. The copybook's own bytes do not
     * change when such a program is added, so without this it would stay skipped and its finding
     * would never reach FINDING. Findings at or above {@link #GRAPH_ID_BASE} are the linker's and
     * are rewritten wholesale, so they are left out of the comparison.
     */
    private boolean findingsDiffer(long id, int fresh) {
        long persisted = dao.findFindingsBySource(id).stream()
                .filter(finding -> finding.id() < GRAPH_ID_BASE).count();
        return persisted != fresh;
    }

    private void writeSources(String root, List<SourceUnit> targets,
            Map<String, SourceRecord> existingByPath, Map<String, String> hashByRel) {
        for (SourceUnit unit : targets) {
            long id = idByRel.get(unit.relPath());
            if (existingByPath.containsKey(unit.relPath())) {
                dao.deleteSourceCascade(id);
                dao.deleteCallEdgesTo(id, IncrementalAnalysisPlanner.COPY_EDGE_KIND);
                dao.deleteCallEdgesTo(id, IncrementalAnalysisPlanner.INCLUDE_EDGE_KIND);
                dao.deleteCallEdgesFrom(id, IncrementalAnalysisPlanner.EXECUTION_EDGE_KIND);
            }
            byte[] bytes = set.bytes().get(unit.relPath());
            DecodedSource decoded = set.decoded().get(unit.relPath());
            String codepage = decoded == null ? null : decoded.encoding().detectedCharset();
            dao.insertSource(new SourceRecord(id, root, unit.relPath(), codepage,
                    hashByRel.get(unit.relPath()), bytes.length));
            for (Finding finding : rows.findingsOf(unit)) {
                rows.writeFinding(id, finding);
            }
            if (decoded == null) {
                rows.upsertNode(new NodeRecord(id, nodeTypeOf(unit.kind()), unit.fileName()));
            }
        }
    }

    private void writeCopybookNodes(List<SourceUnit> targets) {
        for (SourceUnit unit : targets) {
            if (unit.kind() == AssetKind.COPYBOOK && set.decoded().containsKey(unit.relPath())) {
                rows.upsertNode(new NodeRecord(idByRel.get(unit.relPath()), nodeTypeOf(unit.kind()),
                        unit.fileName()));
            }
        }
    }

    private void writeBms(List<SourceUnit> targets) {
        for (SourceUnit unit : targets) {
            if (unit.kind() != AssetKind.BMS || !set.decoded().containsKey(unit.relPath())) {
                continue;
            }
            long id = idByRel.get(unit.relPath());
            List<BmsMapset> mapsets = set.mapsetsByPath().getOrDefault(unit.relPath(), List.of());
            String label = mapsets.isEmpty() ? unit.fileName() : mapsets.get(0).name();
            rows.upsertNode(new NodeRecord(id, nodeTypeOf(AssetKind.BMS), label));
        }
    }

    /**
     * An SQL script and the statements it holds. The script is the file, not a program, so the node
     * is labelled by the file name and the statements carry no program: what a script runs, it runs
     * on its own. A routine the script defines is a node of the call graph layer, written with it.
     */
    private void writeSqlScripts(List<SourceUnit> targets) {
        for (SourceUnit unit : targets) {
            if (unit.kind() != AssetKind.SQL || !set.decoded().containsKey(unit.relPath())) {
                continue;
            }
            long id = idByRel.get(unit.relPath());
            rows.upsertNode(new NodeRecord(id, nodeTypeOf(AssetKind.SQL), unit.fileName()));
            rows.writeSqlStatements(id, null,
                    set.sqlByPath().getOrDefault(unit.relPath(), List.of()));
        }
    }

    /**
     * An Easytrieve member and the SQL statements it holds, and the IMS generations. Each is a
     * file of its own kind: the node carries the kind and the name a reader knows the asset by —
     * the member name of a program, the database or PSB name a generation gives. The SQL of an
     * Easytrieve program is written without a PROGRAM row, as a script's is, because the PROGRAM
     * and PARAGRAPH tables describe COBOL.
     */
    private void writeMiddleware(List<SourceUnit> targets) {
        for (SourceUnit unit : targets) {
            if (!set.decoded().containsKey(unit.relPath())) {
                continue;
            }
            long id = idByRel.get(unit.relPath());
            switch (unit.kind()) {
                case EASYTRIEVE -> {
                    // A program is known by its member name, which is what a step executes; a
                    // macro member is no program, and keeps its file name.
                    String label = set.easytrieveByPath().getOrDefault(unit.relPath(), List.of())
                            .stream().filter(program -> !program.macroMember()).findFirst()
                            .map(program -> program.name()).orElse(unit.fileName());
                    rows.upsertNode(new NodeRecord(id, nodeTypeOf(unit.kind()), label));
                    rows.writeSqlStatements(id, null,
                            set.sqlByPath().getOrDefault(unit.relPath(), List.of()));
                }
                case IMS_DBD -> rows.upsertNode(new NodeRecord(id, nodeTypeOf(unit.kind()),
                        set.dbdsByPath().getOrDefault(unit.relPath(), List.of()).stream()
                                .findFirst().map(dbd -> dbd.name()).orElse(unit.fileName())));
                case IMS_PSB -> rows.upsertNode(new NodeRecord(id, nodeTypeOf(unit.kind()),
                        set.psbsByPath().getOrDefault(unit.relPath(), List.of()).stream()
                                .findFirst().map(psb -> psb.name()).orElse(unit.fileName())));
                default -> {
                }
            }
        }
    }

}
