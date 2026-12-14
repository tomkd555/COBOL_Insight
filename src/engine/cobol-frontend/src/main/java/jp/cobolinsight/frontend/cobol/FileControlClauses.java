package jp.cobolinsight.frontend.cobol;

import jp.cobolinsight.core.semantic.FileAccess;
import jp.cobolinsight.core.semantic.FileDefinition;
import org.eclipse.lsp.cobol.common.model.tree.FileEntryNode;
import org.eclipse.lsp.cobol.common.model.tree.Node;
import org.eclipse.lsp.cobol.common.model.tree.ProgramNode;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static jp.cobolinsight.frontend.cobol.SourceLocations.isImplicit;

/** The FILE-CONTROL entries of a program and what their ASSIGN and ORGANIZATION clauses say. */
final class FileControlClauses {

    private FileControlClauses() {
    }

    /**
     * {@code ASSIGN TO UT-S-INFILE}, {@code ASSIGN TO 'INFILE'} and the plain name form, with the
     * {@code DYNAMIC}, {@code EXTERNAL} and {@code VARYING} the clause may carry before the name
     * stepped over — they say how the assignment works, not what it names.
     */
    private static final Pattern ASSIGN_CLAUSE = Pattern.compile(
            "ASSIGN\\s+(?:TO\\s+)?((?:(?:DYNAMIC|EXTERNAL|VARYING)\\s+)*)"
                    + "(?:'([^']*)'|\"([^\"]*)\"|([A-Za-z0-9$#@_-]+))",
            Pattern.CASE_INSENSITIVE);

    /**
     * The device classes an ASSIGN may name in place of a file. A clause that names one of these
     * and nothing after it points at no DD, so the entry carries none.
     */
    private static final Set<String> DEVICE_CLASSES = Set.of("DISK", "DISC", "PRINTER", "TAPE",
            "CARD", "KEYBOARD", "DISPLAY", "UT", "UR", "DA", "AS", "SYSIN", "SYSOUT", "SYSLIST",
            "SYSLST", "SYSPUNCH", "CONSOLE", "COMMITMENT-CONTROL");

    private static final Pattern ORGANIZATION_CLAUSE = Pattern.compile(
            "ORGANIZATION\\s+(?:IS\\s+)?"
                    + "((?:LINE|RECORD|RECORD\\s+BINARY|BINARY)\\s+SEQUENTIAL"
                    + "|SEQUENTIAL|INDEXED|RELATIVE)",
            Pattern.CASE_INSENSITIVE);

    /**
     * The DD name an ASSIGN clause points at, uppercased. A name written in the system form
     * ({@code UT-S-INFILE}, {@code SYS010-UT-INFILE}) names the DD in its last qualifier; a literal
     * is the DD name whole, hyphens and all, because the literal is what the system reads. A clause
     * naming only a device class ({@code ASSIGN TO DISK}) points at no DD and yields none.
     *
     * <p>Neither does {@code ASSIGN TO DYNAMIC WS-TAPE-NAME} or the {@code VARYING} form: what
     * follows is a data item holding the DD name at run time, so which data set the program reads is
     * not in the source. Reading the data item's own name as a DD would put a file in the graph that
     * the JCL never names. {@code EXTERNAL} is different — the name after it is the name.
     */
    private static Optional<String> ddNameOf(String clause) {
        Matcher matcher = ASSIGN_CLAUSE.matcher(clause);
        if (!matcher.find()) {
            return Optional.empty();
        }
        String modifiers = matcher.group(1).toUpperCase(Locale.ROOT);
        if (modifiers.contains("DYNAMIC") || modifiers.contains("VARYING")) {
            return Optional.empty();
        }
        String literal = matcher.group(2) != null ? matcher.group(2) : matcher.group(3);
        if (literal != null) {
            String quoted = literal.trim();
            return quoted.isEmpty() ? Optional.empty()
                    : Optional.of(quoted.toUpperCase(Locale.ROOT));
        }
        String name = matcher.group(4);
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        String upper = name.toUpperCase(Locale.ROOT);
        if (DEVICE_CLASSES.contains(upper)) {
            return Optional.empty();
        }
        String last = upper.substring(upper.lastIndexOf('-') + 1);
        return last.isBlank() ? Optional.empty() : Optional.of(last);
    }

    private static Optional<String> organisationOf(String clause) {
        Matcher matcher = ORGANIZATION_CLAUSE.matcher(clause);
        return matcher.find()
                ? Optional.of(matcher.group(1).replaceAll("\\s+", " ").toUpperCase(Locale.ROOT))
                : Optional.empty();
    }

    /**
     * The SELECT entries of the program, each with the DD name its ASSIGN clause points at and the
     * modes the PROCEDURE DIVISION opens it in. An entry Che4z inserted implicitly names no file
     * of the source and is left out.
     */
    static List<FileDefinition> mapFileControl(ProgramNode program,
            Map<String, Set<FileAccess>> fileAccesses, SourceLocations locations) {
        Map<String, FileDefinition> byName = new LinkedHashMap<>();
        for (Node node : program.getDepthFirstList(FileEntryNode.class::isInstance)) {
            FileEntryNode entry = (FileEntryNode) node;
            if (isImplicit(entry) || entry.getFileName() == null
                    || entry.getFileName().isBlank()) {
                continue;
            }
            String clause = entry.getFileControlClause() == null ? ""
                    : entry.getFileControlClause().replaceAll("\\s+", " ");
            byName.putIfAbsent(entry.getFileName(), new FileDefinition(entry.getFileName(),
                    ddNameOf(clause), organisationOf(clause),
                    fileAccesses.getOrDefault(entry.getFileName(), Set.of()),
                    locations.positionOf(entry.getLocality())));
        }
        return List.copyOf(byName.values());
    }
}
