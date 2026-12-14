package jp.cobolinsight.app.pipeline;

import jp.cobolinsight.app.persistence.model.FindingRecord;
import jp.cobolinsight.app.persistence.model.NodeRecord;
import jp.cobolinsight.app.persistence.model.SqlColumnUseRecord;
import jp.cobolinsight.app.persistence.model.SqlStatementRecord;
import jp.cobolinsight.app.persistence.model.SqlTableUseRecord;
import jp.cobolinsight.core.finding.Finding;
import jp.cobolinsight.core.source.AssetKind;
import jp.cobolinsight.core.sql.SqlColumnRef;
import jp.cobolinsight.core.sql.SqlStatementModel;
import jp.cobolinsight.app.persistence.PersistenceDao;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static jp.cobolinsight.app.pipeline.DetailJson.sqlDetailJson;
import static jp.cobolinsight.app.pipeline.Persist.ID_STRIDE;

/** The rows one scan writes, with the ids it gives them; shared by the writers of each asset kind. */
final class PersistRows {

    private final SourceSet set;
    private final PersistenceDao dao;
    private final Map<String, Long> idByRel;
    private final Map<Long, Integer> findingSeqBySource;

    PersistRows(SourceSet set, PersistenceDao dao, Map<String, Long> idByRel,
            Map<Long, Integer> findingSeqBySource) {
        this.set = set;
        this.dao = dao;
        this.idByRel = idByRel;
        this.findingSeqBySource = findingSeqBySource;
    }

    SourceSet set() {
        return set;
    }

    PersistenceDao dao() {
        return dao;
    }

    /** SOURCE.id by the path of each unit of the walk. */
    Map<String, Long> idByRel() {
        return idByRel;
    }

    /** Decode, parse and SQL findings recorded against one source, in the order they happened. */
    List<Finding> findingsOf(SourceUnit unit) {
        return set.findingsOf(unit.relPath());
    }

    /**
     * The embedded SQL statements of one COBOL source, in the order they appear in it, DEGRADED
     * ones included: a statement the grammar would not read is still a statement, and the tables
     * and cursor a keyword scan recovered are what an inventory of the estate is built from.
     * {@code programId} is null where the source held no PROGRAM row of its own.
     */
    void writeSqlStatements(long sourceId, Long programId,
            List<SqlStatementModel> statements) {
        // A statement taken in through a COPY carries the copybook's lines, so its own file goes
        // with them; the source it belongs to stays source_id.
        long statementSeq = 0;
        long tableUseSeq = 0;
        long columnUseSeq = 0;
        for (SqlStatementModel statement : statements) {
            long statementId = sourceId * ID_STRIDE + (++statementSeq);
            dao.insertSqlStatement(new SqlStatementRecord(statementId, sourceId, programId,
                    (int) statementSeq, statement.kind().name(),
                    statement.cursorName().orElse(null), statement.range().start().line(),
                    statement.range().end().line(), statement.analysis().name(),
                    statement.originalText(), fileOf(statement.range().start().file()),
                    sqlDetailJson(statement)));
            for (Map.Entry<String, String> entry : statement.tableAccess().entrySet()) {
                dao.insertSqlTableUse(new SqlTableUseRecord(sourceId * ID_STRIDE + (++tableUseSeq),
                        statementId, entry.getKey(), entry.getValue()));
            }
            for (SqlColumnRef column : statement.columnRefs()) {
                dao.insertSqlColumnUse(new SqlColumnUseRecord(
                        sourceId * ID_STRIDE + (++columnUseSeq), statementId,
                        column.table().orElse(null), column.column()));
            }
        }
    }

    /**
     * One position's file as SOURCE.path spells it: relative to the asset folder with forward
     * slashes, so a row names the same file the SOURCE table does and no machine's own checkout
     * directory reaches the database. A file outside the folder keeps its absolute path.
     *
     * <p>Not every position names a path at all: Che4z hands back its own {@code implicit:} URI for
     * the code it inserts itself. The row then keeps that text, because the alternative is an
     * exception thrown inside the write transaction, which would cost the whole scan.
     */
    String fileOf(String path) {
        try {
            return Paths.relativizeOrAbsolute(set.root(), Path.of(path));
        } catch (InvalidPathException e) {
            return path;
        }
    }

    /** NODE.type for an asset kind. The graph layer overwrites it where an asset is unanalysable. */
    static String nodeTypeOf(AssetKind kind) {
        return switch (kind) {
            case BMS -> "BMS";
            case COBOL -> "PROGRAM";
            case COPYBOOK -> "COPYBOOK";
            case JCL -> "JCL";
            case SQL -> "SQL";
            case EASYTRIEVE -> "EASYTRIEVE";
            // The two IMS generations carry the kind of the graph node they stand for, so the
            // asset and its node in the call graph are one row of one type.
            case IMS_DBD -> "IMS_DATABASE";
            case IMS_PSB -> "IMS_PSB";
        };
    }

    void upsertNode(NodeRecord node) {
        if (dao.findNode(node.id()).isPresent()) {
            dao.updateNode(node);
        } else {
            dao.insertNode(node);
        }
    }

    void writeFinding(long sourceId, Finding finding) {
        int seq = findingSeqBySource.merge(sourceId, 1, Integer::sum);
        dao.insertFinding(new FindingRecord(sourceId * ID_STRIDE + seq, finding.ruleId(),
                finding.level().name(), sourceId, finding.location().line(),
                finding.location().column(), finding.message()));
    }
}
