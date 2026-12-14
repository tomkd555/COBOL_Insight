package jp.cobolinsight.app.pipeline;

import jp.cobolinsight.core.finding.CodeFlow;
import jp.cobolinsight.core.finding.CodeFlowStep;
import jp.cobolinsight.core.finding.Finding;
import jp.cobolinsight.core.finding.FixSuggestion;
import jp.cobolinsight.core.finding.TextEdit;
import jp.cobolinsight.core.source.SourcePosition;
import jp.cobolinsight.core.source.SourceRange;
import jp.cobolinsight.rules.sarif.SarifWriter;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Rewrites the paths a finding carries relative to the asset folder, for a SARIF document. */
final class FindingPaths {

    private FindingPaths() {
    }

    static void normalize(List<Finding> findings, Map<Path, String> relByAbs,
            List<Path> searchPaths) {
        List<Finding> normalized = findings.stream()
                .map(finding -> relativize(finding, relByAbs, searchPaths)).toList();
        findings.clear();
        findings.addAll(normalized);
        findings.sort(SarifWriter.findingOrder());
    }

    /** Rewrites a finding, its taint path and its fix edits to asset-folder-relative paths. */
    private static Finding relativize(Finding finding, Map<Path, String> relByAbs, List<Path> searchPaths) {
        List<CodeFlow> codeFlows = new ArrayList<>();
        for (CodeFlow codeFlow : finding.codeFlows()) {
            List<CodeFlowStep> steps = new ArrayList<>();
            for (CodeFlowStep step : codeFlow.steps()) {
                steps.add(new CodeFlowStep(relativize(step.position(), relByAbs, searchPaths),
                        step.message()));
            }
            codeFlows.add(new CodeFlow(steps));
        }
        List<FixSuggestion> fixes = new ArrayList<>();
        for (FixSuggestion fix : finding.fixes()) {
            List<TextEdit> edits = new ArrayList<>();
            for (TextEdit edit : fix.edits()) {
                edits.add(new TextEdit(new SourceRange(
                        relativize(edit.range().start(), relByAbs, searchPaths),
                        relativize(edit.range().end(), relByAbs, searchPaths)),
                        edit.replacement()));
            }
            fixes.add(new FixSuggestion(fix.description(), edits));
        }
        return new Finding(finding.ruleId(), finding.level(), finding.message(),
                relativize(finding.location(), relByAbs, searchPaths), codeFlows, fixes);
    }

    /**
     * Replaces an absolute file with its path relative to the asset folder. A file the folder
     * cannot account for is tried against each COPY search path the caller passed; one that
     * matches none stays absolute. A PROC or INCLUDE member reached through {@code --proc-path} is
     * one of those: relative to its library it would read as a file of the asset folder's root,
     * and the SARIF names no base directory that would say otherwise.
     */
    private static SourcePosition relativize(SourcePosition position, Map<Path, String> relByAbs,
            List<Path> searchPaths) {
        Path file;
        try {
            file = Path.of(position.file());
        } catch (InvalidPathException e) {
            return position;
        }
        if (!file.isAbsolute()) {
            return position;
        }
        Path normalized = file.normalize();
        String rel = relByAbs.get(normalized);
        if (rel == null) {
            for (Path dir : searchPaths) {
                Path base = dir.toAbsolutePath().normalize();
                if (normalized.startsWith(base)) {
                    rel = base.relativize(normalized).toString().replace('\\', '/');
                    break;
                }
            }
        }
        if (rel == null) {
            return position;
        }
        return new SourcePosition(rel, position.line(), position.column(), position.byteOffset());
    }
}
