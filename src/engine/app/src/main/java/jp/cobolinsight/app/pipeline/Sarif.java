package jp.cobolinsight.app.pipeline;

import jp.cobolinsight.core.finding.Finding;
import jp.cobolinsight.core.rule.Command;
import jp.cobolinsight.core.rule.Rule;
import jp.cobolinsight.rules.sarif.SarifWriter;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static jp.cobolinsight.app.pipeline.FindingPaths.normalize;

/**
 * Normalises the findings of one command and renders them as SARIF 2.1.0.
 *
 * <p>Normalising means the output is the same for the same input: every path — the finding's own,
 * each step of a taint path, each edit range of a fix — is rewritten relative to the asset folder,
 * the COPY search paths or the procedure libraries, and the findings are ordered by file, line,
 * column, rule and message.
 */
public record Sarif(Command command) implements Step {

    @Override
    public void apply(SourceSet s) {
        // The whole walk names the files, so a finding keeps the path a whole-folder run gives it
        // even when a scope left its file out of the units.
        Map<Path, String> relByAbs = s.relPathByAbsPath();
        List<Path> searchPaths = s.copybookSearchPaths();
        List<Finding> ruleFindings = s.ruleFindings(command);
        normalize(ruleFindings, relByAbs, searchPaths);

        // toJson sorts its own copy, so the merged list needs no sort of its own here; normalize's
        // sort above stays because s.findings() and s.ruleFindings(command) are read by more than
        // just this writer (LintRunner exposes ruleFindings(SQL_LINT) without re-sorting it).
        List<Finding> all = new ArrayList<>(ruleFindings);
        if (command != Command.SQL_LINT) {
            // Decode/parse failures are reported once, in the LINT SARIF; SQL_LINT carries only
            // its own rule findings, so a failure is not counted three times (DB + both files).
            normalize(s.findings(), relByAbs, searchPaths);
            all.addAll(s.findings());
        }
        // The pipeline's own finding ids are not rules, so the catalogue holds no descriptor for
        // them; without one a reader of the SARIF has neither a name nor help text for the id.
        // Only the document that carries those findings lists them.
        List<Rule> descriptors = new ArrayList<>(s.rulesFor(command));
        if (command != Command.SQL_LINT) {
            descriptors.addAll(PipelineDiagnostics.all());
        }
        // The scope goes into the file itself: a reader who has only the SARIF would otherwise
        // take a run over one folder for a run over the whole estate.
        s.sarif(command, SarifWriter.toJson(descriptors, all, s.options().scope().written()));
    }

}
