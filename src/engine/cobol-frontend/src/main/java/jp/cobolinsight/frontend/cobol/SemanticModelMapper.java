package jp.cobolinsight.frontend.cobol;

import jp.cobolinsight.core.semantic.CobolSemanticModel;
import jp.cobolinsight.core.semantic.CompoundStatement;
import jp.cobolinsight.core.semantic.ControlKind;
import jp.cobolinsight.core.semantic.DataItem;
import jp.cobolinsight.core.semantic.GoToStatement;
import jp.cobolinsight.core.semantic.NestedBranches;
import jp.cobolinsight.core.semantic.Procedure;
import jp.cobolinsight.core.semantic.ProcedureKind;
import jp.cobolinsight.core.semantic.SimpleStatement;
import jp.cobolinsight.core.semantic.Statement;
import jp.cobolinsight.core.semantic.StatementBlock;
import org.eclipse.lsp.cobol.common.model.Locality;
import org.eclipse.lsp.cobol.common.model.tree.CopyNode;
import org.eclipse.lsp.cobol.common.model.tree.DivisionNode;
import org.eclipse.lsp.cobol.common.model.tree.EvaluateNode;
import org.eclipse.lsp.cobol.common.model.tree.EvaluateWhenNode;
import org.eclipse.lsp.cobol.common.model.tree.EvaluateWhenOtherNode;
import org.eclipse.lsp.cobol.common.model.tree.ExitNode;
import org.eclipse.lsp.cobol.common.model.tree.GoBackNode;
import org.eclipse.lsp.cobol.common.model.tree.GoToNode;
import org.eclipse.lsp.cobol.common.model.tree.IfElseNode;
import org.eclipse.lsp.cobol.common.model.tree.IfNode;
import org.eclipse.lsp.cobol.common.model.tree.Node;
import org.eclipse.lsp.cobol.common.model.tree.ParagraphNode;
import org.eclipse.lsp.cobol.common.model.tree.PerformNode;
import org.eclipse.lsp.cobol.common.model.tree.PerformUntilNode;
import org.eclipse.lsp.cobol.common.model.tree.ProcedureDivisionBodyNode;
import org.eclipse.lsp.cobol.common.model.tree.ProcedureSectionNode;
import org.eclipse.lsp.cobol.common.model.tree.ProgramNode;
import org.eclipse.lsp.cobol.common.model.tree.SentenceNode;
import org.eclipse.lsp.cobol.common.model.tree.StopNode;
import org.eclipse.lsp.cobol.common.model.tree.SubroutineNode;
import org.eclipse.lsp.cobol.common.model.variables.DivisionType;
import org.eclipse.lsp.cobol.common.model.tree.ExecCicsAbendNode;
import org.eclipse.lsp.cobol.implicitDialects.cics.nodes.ExecCicsHandleNode;
import org.eclipse.lsp.cobol.implicitDialects.cics.nodes.ExecCicsNode;
import org.eclipse.lsp.cobol.implicitDialects.cics.nodes.ExecCicsReturnNode;
import org.eclipse.lsp.cobol.implicitDialects.sql.node.ExecSqlNode;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import static jp.cobolinsight.frontend.cobol.ExecBlocks.absorbedExecBlocks;
import static jp.cobolinsight.frontend.cobol.ExecBlocks.callLocality;
import static jp.cobolinsight.frontend.cobol.ExecBlocks.isExecBlock;
import static jp.cobolinsight.frontend.cobol.FileControlClauses.mapFileControl;
import static jp.cobolinsight.frontend.cobol.StatementRelations.dependingOn;
import static jp.cobolinsight.frontend.cobol.StatementRelations.targetSections;
import static jp.cobolinsight.frontend.cobol.StatementNodes.isStatementNode;

/**
 * Converts Che4z's AST (plus CST supplementation) into engine-api's normalized semantic model.
 *
 * <p>Syntax for which Che4z does not build a dedicated node is filled in from the original text.
 * The IF condition and the EVALUATE selector are held as the original text spanning their child
 * nodes' combined range, and the verb is looked up via the CST index. Definitions Che4z implicitly
 * inserts (such as SQLCA) appear under a URI with no real file, so they are excluded from the
 * semantic model.
 */
final class SemanticModelMapper {

    private final String sourceFilePath;
    private final SourceTexts texts;
    private final CstCapture cstCapture;

    private String programId;
    /** Each EXEC block a COPY brings into the PROCEDURE DIVISION, to that COPY statement. */
    private final Map<Node, CopyNode> copyOfBlock = new IdentityHashMap<>();
    /** Each COPY statement of the PROCEDURE DIVISION, to its EXEC blocks in copybook order. */
    private final Map<CopyNode, List<Node>> blocksOfCopy = new IdentityHashMap<>();
    /** The COPY statements Che4z hangs at procedure level, by the procedure they stand in. */
    private final Map<Node, List<CopyNode>> copiesOwnedBy = new IdentityHashMap<>();
    private final SourceLocations locations;
    private final DataItemMapper dataItemMapper;
    private final CopiedBlocks copiedBlocks;
    private final StatementNodes statementNodes;
    private StatementRelations relations;

    SemanticModelMapper(String sourceFilePath, SourceTexts texts, CstCapture cstCapture) {
        this.sourceFilePath = sourceFilePath;
        this.texts = texts;
        this.cstCapture = cstCapture;
        this.locations = new SourceLocations(sourceFilePath, texts);
        this.dataItemMapper = new DataItemMapper(locations);
        this.copiedBlocks = new CopiedBlocks(copyOfBlock, blocksOfCopy, copiesOwnedBy, locations);
        this.statementNodes = new StatementNodes(texts, cstCapture);
    }

    CobolSemanticModel map(ProgramNode program) {
        programId = program.getProgramName();
        relations = new StatementRelations(programId, texts, locations);
        List<DataItem> dataItems = mapDataDivision(program);
        List<Procedure> procedures = mapProcedureDivision(program);
        relations.collectOpenModes(program);
        return new CobolSemanticModel(programId, sourceFilePath, dataItems, procedures,
                relations.calls(), relations.performs(), relations.embeddedBlocks(),
                cstCapture == null ? List.of() : cstCapture.copyExpansions(),
                cstCapture == null ? List.of() : cstCapture.copyInlineExpansions(),
                mapFileControl(program, relations.fileAccesses(), locations));
    }

    private List<DataItem> mapDataDivision(ProgramNode program) {
        List<DataItem> items = new ArrayList<>();
        for (Node child : program.getChildren()) {
            if (child instanceof DivisionNode division
                    && division.getDivisionType() == DivisionType.DATA_DIVISION) {
                dataItemMapper.collectDataItems(division, items);
                // DECLARE CURSOR and DCLGEN DECLARE TABLE live in WORKING-STORAGE as often as
                // in the PROCEDURE DIVISION; the SQL rules must see them either way.
                division.getDepthFirstStream()
                        .filter(ExecSqlNode.class::isInstance)
                        .forEach(relations::mapEmbeddedSql);
            }
        }
        return items;
    }

    /**
     * Name of the procedure that holds the sentences written straight under the PROCEDURE
     * DIVISION header. The blank keeps it clear of every paragraph name a program can declare,
     * because a COBOL word holds no blank.
     */
    static final String IMPLICIT_PROCEDURE_NAME = "PROCEDURE DIVISION";

    private List<Procedure> mapProcedureDivision(ProgramNode program) {
        copiedBlocks.assignCopiedBlocks(program);
        List<Procedure> procedures = new ArrayList<>();
        collectProcedures(program, procedures, Optional.empty());
        return procedures;
    }

    private void collectProcedures(Node parent, List<Procedure> out, Optional<String> section) {
        List<Node> sentences = parent.getChildren().stream()
                .filter(SentenceNode.class::isInstance).toList();
        boolean ownBlocks = parent instanceof ProcedureDivisionBodyNode
                && (parent.getChildren().stream().anyMatch(ExecBlocks::isExecBlock)
                        || copiesOwnedBy.getOrDefault(parent, List.of()).stream()
                                .anyMatch(blocksOfCopy::containsKey));
        if ((!sentences.isEmpty() || ownBlocks) && !(parent instanceof ProcedureSectionNode)) {
            // Sentences that hang off the PROCEDURE DIVISION itself, before any paragraph or
            // section header, belong to no procedure. Map them as one implicit procedure, or the
            // semantic model, the CFG and data flow never see them. A section's own sentences are
            // already mapped with the section, so a section is left out here.
            out.add(new Procedure(IMPLICIT_PROCEDURE_NAME, ProcedureKind.PARAGRAPH, section,
                    mapStatements(parent, IMPLICIT_PROCEDURE_NAME),
                    sentences.isEmpty() ? locations.rangeOf(parent.getLocality())
                            : locations.sentenceExtent(parent, sentences)));
        }
        for (Node child : parent.getChildren()) {
            if (child instanceof ProcedureSectionNode sectionNode) {
                out.add(mapProcedure(sectionNode, sectionNode.getName(), ProcedureKind.SECTION,
                        Optional.empty()));
                collectProcedures(child, out, Optional.of(sectionNode.getName()));
            } else if (child instanceof ParagraphNode paragraph) {
                out.add(mapProcedure(paragraph, paragraph.getName(), ProcedureKind.PARAGRAPH,
                        section));
            } else {
                collectProcedures(child, out, section);
            }
        }
    }

    private Procedure mapProcedure(Node block, String name, ProcedureKind kind,
            Optional<String> section) {
        return new Procedure(name, kind, section, mapStatements(block, name),
                locations.rangeOf(block.getLocality()));
    }

    private List<Statement> mapStatements(Node block, String procedureName) {
        List<Node> children = new ArrayList<>();
        for (Node child : block.getChildren()) {
            if (child instanceof SentenceNode) {
                children.addAll(child.getChildren());
            } else if (isExecBlock(child)) {
                children.add(child);
            }
        }
        children.addAll(copiesOwnedBy.getOrDefault(block, List.of()));
        List<Statement> statements = new ArrayList<>();
        for (Node statementNode : copiedBlocks.inWrittenOrder(children)) {
            if (isStatementNode(statementNode)) {
                addStatement(statementNode, procedureName, statements);
            }
        }
        return statements;
    }

    /**
     * Maps one statement node into {@code out}. A CALL is followed there by the EXEC blocks Che4z
     * read into its USING list, each as the statement it is.
     */
    private void addStatement(Node node, String procedureName, List<Statement> out) {
        out.add(mapStatement(node, procedureName));
        if (node instanceof SubroutineNode call) {
            for (Node block : absorbedExecBlocks(call)) {
                out.add(mapStatement(block, procedureName));
            }
        }
    }

    private Statement mapStatement(Node node, String procedureName) {
        if (node instanceof IfNode ifNode) {
            return mapIf(ifNode, procedureName);
        }
        if (node instanceof EvaluateNode evaluateNode) {
            return mapEvaluate(evaluateNode, procedureName);
        }
        if (node instanceof PerformNode perform && perform.isInline()) {
            return mapInlinePerform(perform, procedureName);
        }
        if (node instanceof PerformNode perform) {
            relations.addPerform(procedureName, perform);
            return simple("PERFORM", node);
        }
        if (node instanceof GoToNode goTo) {
            return new GoToStatement(goTo.getTargets(), dependingOn(goTo),
                    locations.rangeOf(goTo.getLocality()), targetSections(goTo));
        }
        if (node instanceof SubroutineNode call) {
            Locality locality = callLocality(call);
            relations.mapCall(call, locality);
            // What an ON EXCEPTION or ON OVERFLOW phrase, or its NOT form, writes.
            relations.collectNested(call, procedureName, true);
            return simple("CALL", locality);
        }
        if (node instanceof ExecSqlNode) {
            relations.mapEmbeddedSql(node);
            return simple("EXEC SQL", node);
        }
        if (node instanceof ExecCicsNode || node instanceof ExecCicsReturnNode
                || node instanceof ExecCicsHandleNode || node instanceof ExecCicsAbendNode) {
            relations.mapEmbeddedCics(node);
            return simple("EXEC CICS", node);
        }
        if (node instanceof StopNode) {
            return simple("STOP", node);
        }
        if (node instanceof GoBackNode) {
            return simple("GOBACK", node);
        }
        if (node instanceof ExitNode) {
            return simple("EXIT", node);
        }
        String verb = statementNodes.resolveVerb(node);
        if ("SORT".equals(verb) || "MERGE".equals(verb)) {
            String text = NestedBranches.withoutCommentLines(texts.textOf(node.getLocality()))
                    .replaceAll("\\s+", " ").toUpperCase(Locale.ROOT);
            relations.collectSortProcedures(text, node, procedureName);
            relations.collectSortFiles(text);
        }
        relations.collectNested(node, procedureName, false);
        return simple(verb, node);
    }

    private CompoundStatement mapIf(IfNode ifNode, String procedureName) {
        List<Node> condition = new ArrayList<>();
        List<Statement> thenStatements = new ArrayList<>();
        List<Statement> elseStatements = new ArrayList<>();
        boolean hasElse = false;
        for (Node child : copiedBlocks.inWrittenOrder(ifNode)) {
            if (child instanceof IfElseNode elseNode) {
                hasElse = true;
                for (Node elseChild : copiedBlocks.inWrittenOrder(elseNode)) {
                    if (isStatementNode(elseChild)) {
                        addStatement(elseChild, procedureName, elseStatements);
                    }
                }
            } else if (isStatementNode(child)) {
                addStatement(child, procedureName, thenStatements);
            } else if (thenStatements.isEmpty()) {
                condition.add(child);
            }
        }
        List<StatementBlock> blocks = new ArrayList<>();
        blocks.add(new StatementBlock("THEN", thenStatements));
        if (hasElse) {
            blocks.add(new StatementBlock("ELSE", elseStatements));
        }
        return new CompoundStatement(ControlKind.BRANCH, locations.spanText(condition), blocks,
                locations.rangeOf(ifNode.getLocality()));
    }

    private CompoundStatement mapEvaluate(EvaluateNode evaluateNode, String procedureName) {
        List<Node> selector = new ArrayList<>();
        List<StatementBlock> blocks = new ArrayList<>();
        String currentLabel = null;
        List<Statement> currentStatements = new ArrayList<>();
        for (Node child : copiedBlocks.inWrittenOrder(evaluateNode)) {
            if (child instanceof EvaluateWhenNode when) {
                if (currentLabel != null) {
                    blocks.add(new StatementBlock(currentLabel, currentStatements));
                }
                currentLabel = whenLabel(when);
                currentStatements = new ArrayList<>();
            } else if (child instanceof EvaluateWhenOtherNode other) {
                if (currentLabel != null) {
                    blocks.add(new StatementBlock(currentLabel, currentStatements));
                    currentLabel = null;
                }
                List<Statement> otherStatements = new ArrayList<>();
                for (Node otherChild : copiedBlocks.inWrittenOrder(other)) {
                    if (isStatementNode(otherChild)) {
                        addStatement(otherChild, procedureName, otherStatements);
                    }
                }
                blocks.add(new StatementBlock("OTHER", otherStatements));
            } else if (isStatementNode(child)) {
                if (currentLabel == null) {
                    // Assumes no statement appears before WHEN. If one does, keep it in an
                    // anonymous block instead of discarding it
                    currentLabel = "";
                }
                addStatement(child, procedureName, currentStatements);
            } else if (currentLabel == null && blocks.isEmpty()) {
                selector.add(child);
            }
        }
        if (currentLabel != null) {
            blocks.add(new StatementBlock(currentLabel, currentStatements));
        }
        if (blocks.isEmpty()) {
            blocks.add(new StatementBlock("", List.of()));
        }
        return new CompoundStatement(ControlKind.BRANCH, locations.spanText(selector), blocks,
                locations.rangeOf(evaluateNode.getLocality()));
    }

    private String whenLabel(EvaluateWhenNode when) {
        String text = texts.textOf(when.getLocality()).trim();
        if (text.toUpperCase(Locale.ROOT).startsWith("WHEN")) {
            text = text.substring(4).trim();
        }
        return text;
    }

    /**
     * An inline PERFORM as a loop. Its condition is the UNTIL phrase, or for a TIMES loop the
     * words before the body ({@code 3 TIMES}); a PERFORM with neither runs its body once, and its
     * condition is empty.
     */
    private CompoundStatement mapInlinePerform(PerformNode perform, String procedureName) {
        List<Statement> body = new ArrayList<>();
        String condition = null;
        for (Node child : copiedBlocks.inWrittenOrder(perform)) {
            if (child instanceof PerformUntilNode until) {
                condition = texts.textOf(until.getLocality()).trim();
            } else if (isStatementNode(child)) {
                addStatement(child, procedureName, body);
            }
        }
        if (condition == null) {
            // Che4z's node starts at the TIMES count, or at the first body statement when the
            // PERFORM writes no loop phrase.
            Locality locality = perform.getLocality();
            org.eclipse.lsp4j.Position end = body.isEmpty() ? null
                    : new org.eclipse.lsp4j.Position(body.get(0).range().start().line() - 1,
                            body.get(0).range().start().column() - 1);
            condition = locality == null || locality.getRange() == null || end == null
                    || !locations.fileOf(locality.getUri()).equals(body.get(0).range().start().file())
                    ? "" : NestedBranches.withoutCommentLines(texts.extract(locality.getUri(),
                            new org.eclipse.lsp4j.Range(locality.getRange().getStart(), end)))
                            .replaceAll("\\s+", " ").trim();
        }
        return new CompoundStatement(ControlKind.LOOP, condition,
                List.of(new StatementBlock("", body)), locations.rangeOf(perform.getLocality()));
    }

    private SimpleStatement simple(String verb, Node node) {
        return simple(verb, node.getLocality());
    }

    private SimpleStatement simple(String verb, Locality locality) {
        return new SimpleStatement(verb, texts.textOf(locality), locations.rangeOf(locality));
    }

}
