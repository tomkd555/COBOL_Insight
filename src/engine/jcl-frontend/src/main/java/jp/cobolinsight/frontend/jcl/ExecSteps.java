package jp.cobolinsight.frontend.jcl;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.antlr.v4.runtime.tree.ParseTree;

import jp.cobolinsight.frontend.jcl.RawJcl.RawStep;
import jp.cobolinsight.frontend.jcl.gen.JCLParser;

import static jp.cobolinsight.frontend.jcl.ContextReads.recovered;
import static jp.cobolinsight.frontend.jcl.ContextReads.unqualifiedCond;
import static jp.cobolinsight.frontend.jcl.ContextReads.written;

/** Reads an EXEC statement into the step it opens, with the guard the enclosing IFs put on it. */
final class ExecSteps {

    private final LineBook lines;
    private final IfGuards ifGuards;
    private int unnamedSteps;

    ExecSteps(LineBook lines, IfGuards ifGuards) {
        this.lines = lines;
        this.ifGuards = ifGuards;
    }

    /** The EXEC statement as a step, or null when recovery left too little of it to read. */
    RawStep execStep(JCLParser.ExecStatementContext exec) {
        if (exec.execPgmStatement() != null) {
            return pgmStep(exec.execPgmStatement());
        }
        return exec.execProcStatement() == null ? null : procStep(exec.execProcStatement());
    }

    private RawStep pgmStep(JCLParser.ExecPgmStatementContext ctx) {
        if (!written(ctx.EXEC()) || recovered(ctx) || ctx.keywordOrSymbolic() == null
                || ctx.keywordOrSymbolic().getText().isBlank()) {
            return null;
        }
        String condition = null;
        Map<String, String> parameters = new LinkedHashMap<>();
        JclParameters.putAll(parameters, ctx.execParameter(), lines.salvagedAt(lines.line(ctx)));
        for (JCLParser.ExecParameterContext parm : ctx.execParameter()) {
            if (unqualifiedCond(parm.execParmCOND())) {
                condition = parm.execParmCOND().getText();
            }
        }
        return new RawStep(stepName(ctx.stepName()), true, ctx.keywordOrSymbolic().getText(),
                ifGuards.guarded(condition), Map.of(), parameters, List.of(), List.of(),
                lines.line(ctx));
    }

    private RawStep procStep(JCLParser.ExecProcStatementContext ctx) {
        if (!written(ctx.EXEC()) || recovered(ctx) || ctx.keywordOrSymbolic() == null
                || ctx.keywordOrSymbolic().getText().isBlank()) {
            return null;
        }
        String condition = null;
        Map<String, String> parameters = new LinkedHashMap<>();
        Map<String, String> arguments = new LinkedHashMap<>();
        // The symbolic arguments and the parameter overrides are written mixed together, and the
        // parameter map keeps them in that order; the arguments have a map of their own as well,
        // because they alone open the PROC's scope.
        for (ParseTree child : ctx.children == null ? List.<ParseTree>of() : ctx.children) {
            if (child instanceof JCLParser.ExecProcParmContext parm) {
                if (parm.EXEC_PROC_PARM() == null) {
                    lines.skip(parm);
                    continue;
                }
                JclParameters.put(parameters, parm);
                arguments.put(parm.EXEC_PROC_PARM().getText(),
                        parm.keywordOrSymbolic() == null ? "" : parm.keywordOrSymbolic().getText());
            } else if (child instanceof JCLParser.ExecParameterOverridesContext parm) {
                JclParameters.put(parameters, parm);
                if (unqualifiedCond(parm.execParmCOND())) {
                    condition = parm.execParmCOND().getText();
                }
            }
        }
        return new RawStep(stepName(ctx.stepName()), false, ctx.keywordOrSymbolic().getText(),
                ifGuards.guarded(condition), arguments, parameters, List.of(), List.of(),
                lines.line(ctx));
    }

    private String stepName(JCLParser.StepNameContext ctx) {
        return ctx == null || ctx.getText().isBlank() ? "STEP$" + (++unnamedSteps) : ctx.getText();
    }
}
