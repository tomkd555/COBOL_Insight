package jp.cobolinsight.frontend.cobol;

import jp.cobolinsight.core.semantic.CallKind;
import jp.cobolinsight.core.semantic.CallRelation;
import jp.cobolinsight.core.semantic.EmbeddedBlock;
import jp.cobolinsight.core.semantic.EmbeddedBlockKind;
import jp.cobolinsight.core.semantic.FileAccess;
import jp.cobolinsight.core.semantic.PerformRelation;
import org.eclipse.lsp.cobol.common.model.Locality;
import org.eclipse.lsp.cobol.common.model.ProcedureName;
import org.eclipse.lsp.cobol.common.model.tree.CodeBlockUsageNode;
import org.eclipse.lsp.cobol.common.model.tree.GoToNode;
import org.eclipse.lsp.cobol.common.model.tree.Node;
import org.eclipse.lsp.cobol.common.model.tree.OpenStatementNode;
import org.eclipse.lsp.cobol.common.model.tree.PerformNode;
import org.eclipse.lsp.cobol.common.model.tree.ProgramNode;
import org.eclipse.lsp.cobol.common.model.tree.SubroutineNameNode;
import org.eclipse.lsp.cobol.common.model.tree.SubroutineNode;
import org.eclipse.lsp.cobol.common.model.tree.variable.QualifiedReferenceNode;
import org.eclipse.lsp.cobol.common.model.tree.variable.VariableUsageNode;
import org.eclipse.lsp.cobol.implicitDialects.sql.node.ExecSqlNode;

import java.util.TreeMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static jp.cobolinsight.frontend.cobol.ExecBlocks.callLocality;
import static jp.cobolinsight.frontend.cobol.ExecBlocks.cicsKindOf;
import static jp.cobolinsight.frontend.cobol.ExecBlocks.holdsExecBlock;
import static jp.cobolinsight.frontend.cobol.ExecBlocks.isExecBlock;
import static jp.cobolinsight.frontend.cobol.ExecBlocks.stripQuotes;

/** The CALL, PERFORM, SORT, file and EXEC relations the statements of one program state. */
final class StatementRelations {

    private final String programId;
    private final SourceTexts texts;
    private final SourceLocations locations;
    private final List<CallRelation> calls = new ArrayList<>();
    private final List<PerformRelation> performs = new ArrayList<>();
    private final List<EmbeddedBlock> embeddedBlocks = new ArrayList<>();
    /** File name (case ignored) to the modes the PROCEDURE DIVISION opens it in. */
    private final Map<String, Set<FileAccess>> fileAccesses =
            new TreeMap<>(String.CASE_INSENSITIVE_ORDER);

    StatementRelations(String programId, SourceTexts texts, SourceLocations locations) {
        this.programId = programId;
        this.texts = texts;
        this.locations = locations;
    }

    List<CallRelation> calls() {
        return calls;
    }

    List<PerformRelation> performs() {
        return performs;
    }

    List<EmbeddedBlock> embeddedBlocks() {
        return embeddedBlocks;
    }

    Map<String, Set<FileAccess>> fileAccesses() {
        return fileAccesses;
    }

    /** Records the relation of a PERFORM that names a procedure. */
    void addPerform(String procedureName, PerformNode perform) {
        performs.add(performRelation(procedureName, perform));
    }

    /** Extracts the EXEC CICS operand {@code NAME(value)}. Does not handle nested parentheses. */
    private static final Pattern OPERAND_PATTERN =
            Pattern.compile("([A-Za-z][A-Za-z0-9]*)\\s*\\(\\s*([^()]*?)\\s*\\)");

    /**
     * Records the mode of every OPEN. Che4z builds one node per file named, so an OPEN naming
     * several files applies its mode to each of them with no further work here.
     */
    void collectOpenModes(ProgramNode program) {
        for (Node node : program.getDepthFirstList(OpenStatementNode.class::isInstance)) {
            OpenStatementNode open = (OpenStatementNode) node;
            if (open.getFilename() == null || open.getFilename().getName() == null) {
                continue;
            }
            addFileAccess(open.getFilename().getName(), switch (open.getFileOperationKind()) {
                case INPUT -> FileAccess.INPUT;
                case OUTPUT -> FileAccess.OUTPUT;
                case I_O -> FileAccess.IO;
                case EXTEND -> FileAccess.EXTEND;
            });
        }
    }

    private void addFileAccess(String fileName, FileAccess access) {
        fileAccesses.computeIfAbsent(fileName, k -> EnumSet.noneOf(FileAccess.class)).add(access);
    }

    private static final Pattern SORT_PROCEDURE = Pattern.compile(
            "(?:INPUT|OUTPUT)\\s+PROCEDURE\\s+(?:IS\\s+)?([\\p{L}\\p{N}][\\p{L}\\p{N}-]*)"
                    + "(?:\\s+(?:THRU|THROUGH)\\s+([\\p{L}\\p{N}][\\p{L}\\p{N}-]*))?");

    /**
     * A SORT or MERGE runs its INPUT PROCEDURE and OUTPUT PROCEDURE the way a PERFORM THRU runs
     * a range, so each is recorded as a PERFORM relation on the statement's range. Without this
     * the procedures look unreferenced and their statements unreachable.
     */
    void collectSortProcedures(String text, Node node, String procedureName) {
        Matcher matcher = SORT_PROCEDURE.matcher(text);
        while (matcher.find()) {
            performs.add(new PerformRelation(procedureName, matcher.group(1),
                    Optional.ofNullable(matcher.group(2)), locations.rangeOf(node.getLocality())));
        }
    }

    /** The words of a SORT or MERGE that close the file list a USING or a GIVING opens. */
    private static final Set<String> SORT_KEYWORDS = Set.of("SORT", "MERGE", "USING", "GIVING",
            "ON", "ASCENDING", "DESCENDING", "KEY", "WITH", "DUPLICATES", "IN", "ORDER", "INPUT",
            "OUTPUT", "PROCEDURE", "IS", "THRU", "THROUGH", "SEQUENCE", "COLLATING", "END-SORT",
            "END-MERGE");

    /**
     * A SORT or MERGE reads the files of its USING and writes those of its GIVING, so each side
     * counts as an OPEN of that mode. Neither Che4z node carries the file names, so they are read
     * off the statement text.
     */
    void collectSortFiles(String text) {
        FileAccess mode = null;
        for (String token : text.split("[\\s,;.]+")) {
            if ("USING".equals(token)) {
                mode = FileAccess.INPUT;
            } else if ("GIVING".equals(token)) {
                mode = FileAccess.OUTPUT;
            } else if (SORT_KEYWORDS.contains(token)) {
                mode = null;
            } else if (mode != null && !token.isBlank()) {
                addFileAccess(token, mode);
            }
        }
    }

    /**
     * Picks up what the conditional clause of a statement that is otherwise mapped as a flat
     * statement writes (e.g. READ ... NOT INVALID KEY PERFORM ..., COMPUTE ... ON SIZE ERROR
     * PERFORM ..., READ ... AT END EXEC CICS LINK ... END-EXEC): the relation of a PERFORM, the
     * relation of a CALL, and the block of an EXEC CICS or EXEC SQL. The statement itself is still
     * mapped as a SimpleStatement; only the relations and blocks are recorded. Without this, a
     * paragraph or a program called only from such a place would look like it is referenced from
     * nowhere.
     *
     * <p>With {@code ownCall}, {@code node} is a CALL statement, and the EXEC blocks Che4z read
     * into its USING list are left to {@link #addStatement}, which maps them as statements.
     */
    void collectNested(Node node, String procedureName, boolean ownCall) {
        for (Node child : node.getChildren()) {
            if (ownCall && holdsExecBlock(child)) {
                continue;
            }
            if (child instanceof PerformNode perform && !perform.isInline()) {
                performs.add(performRelation(procedureName, perform));
            } else if (child instanceof SubroutineNode call) {
                mapCall(call, callLocality(call));
            } else if (child instanceof ExecSqlNode) {
                mapEmbeddedSql(child);
            } else if (isExecBlock(child)) {
                mapEmbeddedCics(child);
            }
            collectNested(child, procedureName, false);
        }
    }

    /** The data item a GO TO ... DEPENDING ON names, empty for a GO TO without the phrase. */
    static Optional<String> dependingOn(GoToNode goTo) {
        return goTo.getChildren().stream()
                .filter(QualifiedReferenceNode.class::isInstance)
                .flatMap(reference -> reference.getChildren().stream())
                .filter(VariableUsageNode.class::isInstance)
                .map(usage -> ((VariableUsageNode) usage).getName())
                .filter(name -> name != null && !name.isBlank())
                .findFirst();
    }

    /** The relation a procedure PERFORM makes, with the section each name is qualified by. */
    private PerformRelation performRelation(String procedureName, PerformNode perform) {
        Optional<ProcedureName> thru = Optional.ofNullable(perform.getThru());
        return new PerformRelation(procedureName, perform.getTarget().getName(),
                thru.map(ProcedureName::getName), locations.rangeOf(perform.getLocality()),
                sectionOf(perform.getTarget()), thru.flatMap(StatementRelations::sectionOf));
    }

    private static Optional<String> sectionOf(ProcedureName name) {
        return Optional.ofNullable(name.getInSection()).filter(section -> !section.isBlank());
    }

    /**
     * The section each target of a GO TO is qualified by. Che4z keeps the qualifier on the usage
     * node of each target, one per target in the order written; where the two lists do not line
     * up, every target is read unqualified.
     */
    static List<Optional<String>> targetSections(GoToNode goTo) {
        List<Optional<String>> sections = goTo.getChildren().stream()
                .filter(CodeBlockUsageNode.class::isInstance)
                .map(usage -> Optional.ofNullable(((CodeBlockUsageNode) usage).getOfSection())
                        .filter(section -> !section.isBlank()))
                .toList();
        return sections.size() == goTo.getTargets().size() ? sections
                : Collections.nCopies(goTo.getTargets().size(), Optional.<String>empty());
    }

    void mapCall(SubroutineNode call, Locality locality) {
        SubroutineNameNode nameNode = call.getDepthFirstStream()
                .filter(SubroutineNameNode.class::isInstance)
                .map(SubroutineNameNode.class::cast)
                .findFirst().orElse(null);
        if (nameNode != null && nameNode.getName() != null && !nameNode.getName().isBlank()) {
            // A literal specification becomes a SubroutineNameNode (static CALL)
            calls.add(new CallRelation(programId, CallKind.STATIC, nameNode.getName(),
                    locations.rangeOf(locality)));
            return;
        }
        // For a variable specification (dynamic CALL), the first variable reference names the target
        call.getChildren().stream()
                .filter(QualifiedReferenceNode.class::isInstance)
                .flatMap(n -> n.getChildren().stream())
                .filter(VariableUsageNode.class::isInstance)
                .map(n -> ((VariableUsageNode) n).getName())
                .filter(name -> name != null && !name.isBlank())
                .findFirst()
                .ifPresent(target -> calls.add(new CallRelation(programId, CallKind.DYNAMIC,
                        target, locations.rangeOf(locality))));
    }

    void mapEmbeddedSql(Node node) {
        String text = texts.textOf(node.getLocality());
        if (text.isBlank()) {
            return;
        }
        embeddedBlocks.add(new EmbeddedBlock(EmbeddedBlockKind.SQL, text, Map.of(),
                locations.rangeOf(node.getLocality())));
    }

    void mapEmbeddedCics(Node node) {
        String text = texts.textOf(node.getLocality());
        if (text.isBlank()) {
            return;
        }
        EmbeddedBlockKind kind = cicsKindOf(text);
        Map<String, String> operands = new HashMap<>();
        Matcher matcher = OPERAND_PATTERN.matcher(text);
        while (matcher.find()) {
            operands.putIfAbsent(matcher.group(1).toUpperCase(Locale.ROOT),
                    stripQuotes(matcher.group(2)));
        }
        embeddedBlocks.add(new EmbeddedBlock(kind, text, operands, locations.rangeOf(node.getLocality())));
    }
}
