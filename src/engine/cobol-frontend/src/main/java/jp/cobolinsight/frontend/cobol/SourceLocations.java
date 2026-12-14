package jp.cobolinsight.frontend.cobol;

import jp.cobolinsight.core.source.SourcePosition;
import jp.cobolinsight.core.source.SourceRange;
import org.eclipse.lsp.cobol.common.model.Locality;
import org.eclipse.lsp.cobol.common.model.tree.Node;

import java.util.List;

/** The source positions and text of the nodes one program's mapping reads. */
final class SourceLocations {

    private final String sourceFilePath;
    private final SourceTexts texts;

    SourceLocations(String sourceFilePath, SourceTexts texts) {
        this.sourceFilePath = sourceFilePath;
        this.texts = texts;
    }

    boolean inProgramFile(Locality locality) {
        return locality != null && locality.getRange() != null
                && fileOf(locality.getUri()).equals(sourceFilePath);
    }

    /**
     * The extent of the sentences hanging off {@code block}: the first sentence's start to the
     * last one's end. Falls back to the block itself when the two do not form a range within one
     * file, which a COPY member inside the PROCEDURE DIVISION can cause.
     */
    SourceRange sentenceExtent(Node block, List<Node> sentences) {
        SourcePosition start = rangeOf(sentences.get(0).getLocality()).start();
        SourcePosition end = rangeOf(sentences.get(sentences.size() - 1).getLocality()).end();
        if (!start.file().equals(end.file()) || end.line() < start.line()
                || (end.line() == start.line() && end.column() < start.column())) {
            return rangeOf(block.getLocality());
        }
        return new SourceRange(start, end);
    }

    /**
     * Returns the original text covering the given nodes. Widening the start/end to the
     * minimum/maximum position lets syntax split across multiple nodes, such as a condition
     * expression, be extracted as a single piece of text. Nodes with a URI different from the
     * first node's (on the copybook side) are excluded from the range.
     */
    String spanText(List<Node> nodes) {
        if (nodes.isEmpty()) {
            return "";
        }
        String uri = nodes.get(0).getLocality().getUri();
        org.eclipse.lsp4j.Position start = nodes.get(0).getLocality().getRange().getStart();
        org.eclipse.lsp4j.Position end = nodes.get(0).getLocality().getRange().getEnd();
        for (Node node : nodes) {
            Locality locality = node.getLocality();
            if (locality == null || !uri.equals(locality.getUri())) {
                continue;
            }
            org.eclipse.lsp4j.Range range = locality.getRange();
            if (compare(range.getStart(), start) < 0) {
                start = range.getStart();
            }
            if (compare(range.getEnd(), end) > 0) {
                end = range.getEnd();
            }
        }
        return texts.extract(uri, new org.eclipse.lsp4j.Range(start, end)).trim();
    }

    static int compare(org.eclipse.lsp4j.Position a, org.eclipse.lsp4j.Position b) {
        int lines = Integer.compare(a.getLine(), b.getLine());
        return lines != 0 ? lines : Integer.compare(a.getCharacter(), b.getCharacter());
    }

    static boolean isImplicit(Node node) {
        return node.getLocality() != null && UriPaths.isImplicit(node.getLocality().getUri());
    }

    SourcePosition positionOf(Locality locality) {
        if (locality == null || locality.getRange() == null) {
            return SourcePosition.fileStart(sourceFilePath);
        }
        return new SourcePosition(fileOf(locality.getUri()),
                locality.getRange().getStart().getLine() + 1,
                locality.getRange().getStart().getCharacter() + 1,
                SourcePosition.UNKNOWN_BYTE_OFFSET);
    }

    SourceRange rangeOf(Locality locality) {
        if (locality == null || locality.getRange() == null) {
            SourcePosition start = SourcePosition.fileStart(sourceFilePath);
            return new SourceRange(start, start);
        }
        String file = fileOf(locality.getUri());
        SourcePosition start = new SourcePosition(file,
                locality.getRange().getStart().getLine() + 1,
                locality.getRange().getStart().getCharacter() + 1,
                SourcePosition.UNKNOWN_BYTE_OFFSET);
        SourcePosition end = new SourcePosition(file,
                locality.getRange().getEnd().getLine() + 1,
                locality.getRange().getEnd().getCharacter() + 1,
                SourcePosition.UNKNOWN_BYTE_OFFSET);
        // A node that ends inside a COPY member at the end of the program (a copybook holding
        // the common exit paragraphs) gets its end coordinates from the copybook while its URI
        // stays the program's: the end then precedes the start. Keep the start as the range.
        if (end.line() < start.line()
                || (end.line() == start.line() && end.column() < start.column())) {
            return new SourceRange(start, start);
        }
        return new SourceRange(start, end);
    }

    String fileOf(String uri) {
        if (uri == null) {
            return sourceFilePath;
        }
        if (uri.equals(texts.mainUri())) {
            return sourceFilePath;
        }
        return UriPaths.toPathString(uri);
    }
}
