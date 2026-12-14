package jp.cobolinsight.frontend.cobol;

import jp.cobolinsight.core.semantic.EmbeddedBlockKind;
import org.eclipse.lsp.cobol.common.model.Locality;
import org.eclipse.lsp.cobol.common.model.tree.LiteralNode;
import org.eclipse.lsp.cobol.common.model.tree.Node;
import org.eclipse.lsp.cobol.common.model.tree.SubroutineNode;
import org.eclipse.lsp.cobol.common.model.tree.ExecCicsAbendNode;
import org.eclipse.lsp.cobol.implicitDialects.cics.nodes.ExecCicsHandleNode;
import org.eclipse.lsp.cobol.implicitDialects.cics.nodes.ExecCicsNode;
import org.eclipse.lsp.cobol.implicitDialects.cics.nodes.ExecCicsReturnNode;
import org.eclipse.lsp.cobol.implicitDialects.sql.node.ExecSqlNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static jp.cobolinsight.frontend.cobol.SourceLocations.compare;

/** EXEC blocks among the nodes of a statement, and the CICS command an EXEC CICS block holds. */
final class ExecBlocks {

    private ExecBlocks() {
    }

    /**
     * The EXEC CICS and EXEC SQL blocks Che4z read into the USING list of a CALL. Che4z's grammar
     * takes the placeholder an EXEC block leaves in the COBOL text as one more literal argument, so
     * a CALL with no period after it swallows the blocks that follow it. Each block is a statement
     * of its own, written after the CALL.
     */
    static List<Node> absorbedExecBlocks(SubroutineNode call) {
        List<Node> blocks = new ArrayList<>();
        for (Node child : call.getChildren()) {
            if (holdsExecBlock(child)) {
                child.getDepthFirstStream().filter(ExecBlocks::isExecBlock)
                        .forEach(blocks::add);
            }
        }
        return blocks;
    }

    /** Whether a CALL argument is the placeholder of the EXEC blocks Che4z read into it. */
    static boolean holdsExecBlock(Node node) {
        return node instanceof LiteralNode
                && node.getDepthFirstStream().anyMatch(ExecBlocks::isExecBlock);
    }

    static boolean isExecBlock(Node node) {
        return node instanceof ExecSqlNode || node instanceof ExecCicsNode
                || node instanceof ExecCicsReturnNode || node instanceof ExecCicsHandleNode
                || node instanceof ExecCicsAbendNode;
    }

    /**
     * Where the CALL itself stands: its own locality, ended at its last word before the EXEC blocks
     * {@link #absorbedExecBlocks} gives back to the statements that follow.
     */
    static Locality callLocality(SubroutineNode call) {
        Locality locality = call.getLocality();
        if (locality == null || locality.getRange() == null
                || absorbedExecBlocks(call).isEmpty()) {
            return locality;
        }
        org.eclipse.lsp4j.Position end = null;
        for (Node child : call.getChildren()) {
            Locality own = child.getLocality();
            if (holdsExecBlock(child) || own == null || own.getRange() == null
                    || !locality.getUri().equals(own.getUri())) {
                continue;
            }
            if (end == null || compare(own.getRange().getEnd(), end) > 0) {
                end = own.getRange().getEnd();
            }
        }
        return end == null ? locality : locality.toBuilder()
                .range(new org.eclipse.lsp4j.Range(locality.getRange().getStart(), end)).build();
    }

    static EmbeddedBlockKind cicsKindOf(String text) {
        String normalized = text.replaceAll("\\s+", " ").toUpperCase(Locale.ROOT).trim();
        int index = normalized.indexOf("EXEC CICS");
        String body = index < 0 ? normalized
                : normalized.substring(index + "EXEC CICS".length()).trim();
        if (body.startsWith("SEND MAP")) {
            return EmbeddedBlockKind.CICS_SEND_MAP;
        }
        if (body.startsWith("RECEIVE MAP")) {
            return EmbeddedBlockKind.CICS_RECEIVE_MAP;
        }
        if (body.startsWith("XCTL")) {
            return EmbeddedBlockKind.CICS_XCTL;
        }
        if (body.startsWith("LINK")) {
            return EmbeddedBlockKind.CICS_LINK;
        }
        if (body.startsWith("START")) {
            return EmbeddedBlockKind.CICS_START;
        }
        if (body.startsWith("RETURN")) {
            return body.contains("TRANSID") ? EmbeddedBlockKind.CICS_RETURN_TRANSID
                    : EmbeddedBlockKind.CICS_RETURN;
        }
        if (body.startsWith("HANDLE CONDITION")) {
            return EmbeddedBlockKind.CICS_HANDLE_CONDITION;
        }
        return EmbeddedBlockKind.CICS_OTHER;
    }

    static String stripQuotes(String value) {
        if (value.length() >= 2
                && ((value.startsWith("'") && value.endsWith("'"))
                        || (value.startsWith("\"") && value.endsWith("\"")))) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }
}
