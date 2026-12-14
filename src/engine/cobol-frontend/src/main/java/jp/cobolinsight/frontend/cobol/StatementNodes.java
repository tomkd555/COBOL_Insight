package jp.cobolinsight.frontend.cobol;

import org.eclipse.lsp.cobol.common.model.Locality;
import org.eclipse.lsp.cobol.common.model.tree.CodeBlockUsageNode;
import org.eclipse.lsp.cobol.common.model.tree.CopyNode;
import org.eclipse.lsp.cobol.common.model.tree.EvaluateWhenNode;
import org.eclipse.lsp.cobol.common.model.tree.EvaluateWhenOtherNode;
import org.eclipse.lsp.cobol.common.model.tree.IfElseNode;
import org.eclipse.lsp.cobol.common.model.tree.LiteralNode;
import org.eclipse.lsp.cobol.common.model.tree.Node;
import org.eclipse.lsp.cobol.common.model.tree.PerformUntilNode;
import org.eclipse.lsp.cobol.common.model.tree.SubroutineNameNode;
import org.eclipse.lsp.cobol.common.model.tree.variable.QualifiedReferenceNode;
import org.eclipse.lsp.cobol.common.model.tree.variable.VariableDefinitionNameNode;
import org.eclipse.lsp.cobol.common.model.tree.variable.VariableUsageNode;

import java.util.Locale;

/** Which nodes of a statement container are statements, and the verb each one starts with. */
final class StatementNodes {

    private final SourceTexts texts;
    private final CstCapture cstCapture;

    StatementNodes(SourceTexts texts, CstCapture cstCapture) {
        this.texts = texts;
        this.cstCapture = cstCapture;
    }

    /**
     * Determines a statement's verb. Since Che4z's AST represents many statements with a node
     * that carries no kind of its own, the token at the statement-start position is first looked
     * up from the CST; if the CST is unavailable, the original text's leading word is taken as
     * the verb. If neither is available, returns UNKNOWN.
     */
    String resolveVerb(Node node) {
        Locality locality = node.getLocality();
        if (locality != null && locality.getRange() != null && cstCapture != null) {
            String verb = cstCapture.verbAt(locality.getUri(),
                    locality.getRange().getStart().getLine(),
                    locality.getRange().getStart().getCharacter());
            if (verb != null && !verb.isBlank()) {
                return verb;
            }
        }
        String text = texts.textOf(locality).trim();
        if (!text.isEmpty()) {
            return text.split("\\s+", 2)[0].toUpperCase(Locale.ROOT);
        }
        return "UNKNOWN";
    }

    /**
     * Determines whether a child of a statement container (paragraph, IF branch, etc.) is a target
     * to map as a statement. A COPY statement written after a statement of the same sentence
     * leaves its CopyNode among the sentence's children; the statements it brings in are mapped
     * where they stand, and the node itself is none.
     */
    static boolean isStatementNode(Node node) {
        return !(node instanceof QualifiedReferenceNode
                || node instanceof CopyNode
                || node instanceof VariableUsageNode
                || node instanceof VariableDefinitionNameNode
                || node instanceof LiteralNode
                || node instanceof PerformUntilNode
                || node instanceof CodeBlockUsageNode
                || node instanceof EvaluateWhenNode
                || node instanceof EvaluateWhenOtherNode
                || node instanceof IfElseNode
                || node instanceof SubroutineNameNode);
    }
}
