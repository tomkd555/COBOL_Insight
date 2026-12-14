package jp.cobolinsight.app.persistence;

import jp.cobolinsight.app.persistence.model.CallEdgeRecord;
import jp.cobolinsight.app.persistence.model.FindingRecord;
import jp.cobolinsight.app.persistence.model.LineMapRecord;
import jp.cobolinsight.app.persistence.model.ParagraphEdgeRecord;
import jp.cobolinsight.app.persistence.model.SourceRecord;

import java.sql.ResultSet;
import java.sql.SQLException;

/** Maps a result set row to the record of its table. */
final class RecordMappers {

    private RecordMappers() {
    }

    static SourceRecord mapSource(ResultSet rs) throws SQLException {
        return new SourceRecord(rs.getLong("id"), rs.getString("root"), rs.getString("path"),
                rs.getString("codepage"), rs.getString("content_hash"), rs.getLong("byte_size"));
    }

    static ParagraphEdgeRecord mapParagraphEdge(ResultSet rs) throws SQLException {
        long id = rs.getLong("id");
        long programSourceId = rs.getLong("program_source_id");
        long fromParagraph = rs.getLong("from_paragraph");
        long toParagraph = rs.getLong("to_paragraph");
        Long to = rs.wasNull() ? null : toParagraph;
        String toName = rs.getString("to_name");
        long thruParagraph = rs.getLong("thru_paragraph");
        Long thru = rs.wasNull() ? null : thruParagraph;
        String thruName = rs.getString("thru_name");
        String kind = rs.getString("kind");
        int line = rs.getInt("line");
        Integer lineOrNull = rs.wasNull() ? null : line;
        return new ParagraphEdgeRecord(id, programSourceId, fromParagraph, to, toName, thru,
                thruName, kind, lineOrNull, rs.getInt("seq"));
    }

    static CallEdgeRecord mapCallEdge(ResultSet rs) throws SQLException {
        long id = rs.getLong("id");
        long fromNode = rs.getLong("from_node");
        long toNode = rs.getLong("to_node");
        String kind = rs.getString("kind");
        String resolution = rs.getString("resolution");
        String hostVar = rs.getString("host_var");
        int seq = rs.getInt("seq");
        int line = rs.getInt("line");
        Integer lineOrNull = rs.wasNull() ? null : line;
        return new CallEdgeRecord(id, fromNode, toNode, kind, resolution, hostVar, seq,
                lineOrNull, rs.getString("access"), rs.getString("attrs_json"));
    }

    static FindingRecord mapFinding(ResultSet rs) throws SQLException {
        return new FindingRecord(rs.getLong("id"), rs.getString("rule_id"), rs.getString("level"),
                rs.getLong("source_id"), rs.getInt("start_line"), rs.getInt("start_col"),
                rs.getString("message"));
    }

    static LineMapRecord mapLineMap(ResultSet rs) throws SQLException {
        return new LineMapRecord(rs.getLong("id"), rs.getLong("cobol_source_id"),
                rs.getInt("cobol_line_start"), rs.getInt("cobol_line_end"), rs.getString("gen_file"),
                rs.getInt("gen_line_start"), rs.getInt("gen_line_end"), rs.getString("kind"),
                rs.getString("note"), rs.getString("anchor_id"));
    }
}
