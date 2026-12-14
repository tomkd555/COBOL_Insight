package jp.cobolinsight.frontend.jcl;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.antlr.v4.runtime.ParserRuleContext;

import jp.cobolinsight.frontend.jcl.RawJcl.RawDd;
import jp.cobolinsight.frontend.jcl.RawJcl.RawItem;
import jp.cobolinsight.frontend.jcl.RawJcl.RawJob;
import jp.cobolinsight.frontend.jcl.gen.JCLParser;

import static jp.cobolinsight.frontend.jcl.ContextReads.recovered;
import static jp.cobolinsight.frontend.jcl.ContextReads.written;
import static jp.cobolinsight.frontend.jcl.JclModelListener.ACCOUNT;
import static jp.cobolinsight.frontend.jcl.JclModelListener.JOBLIB;
import static jp.cobolinsight.frontend.jcl.JclModelListener.PROGRAMMER;
import static jp.cobolinsight.frontend.jcl.JclModelListener.SYSCHK;

/** The job being read: its JOB card and the statements of the job rather than of a step. */
final class OpenJob {

    private final LineBook lines;
    /** The JCLLIB ORDER libraries of the job being read, which the next job does not inherit. */
    private final Set<String> jcllib = new LinkedHashSet<>();
    private String jobName;
    private String jobCondition;
    private int jobLine;
    private Map<String, String> jobParameters = new LinkedHashMap<>();
    private final List<RawDd> joblib = new ArrayList<>();
    private RawDd syschk;
    private final Map<String, Map<String, String>> outputStatements = new LinkedHashMap<>();
    /** The DD name a JOBLIB concatenation carries on from. */
    private String joblibName;

    OpenJob(LineBook lines) {
        this.lines = lines;
    }

    /** Starts the job a JOB card names, the card already checked to be read whole. */
    void open(JCLParser.JobCardContext ctx) {
        lines.modelled(ctx);
        jobName = ctx.jobName().getText();
        jobLine = lines.line(ctx);
        jobParameters = new LinkedHashMap<>();
        // The accounting information and the programmer name are positional, so they carry no
        // keyword of their own; the model gives them one rather than losing them.
        String accounting = ctx.jobAccountingInformation().stream()
                .map(ParserRuleContext::getText).collect(Collectors.joining(","));
        if (!accounting.isBlank()) {
            jobParameters.put(ACCOUNT, accounting);
        }
        if (ctx.jobProgrammerName() != null && !ctx.jobProgrammerName().getText().isBlank()) {
            jobParameters.put(PROGRAMMER, ctx.jobProgrammerName().getText());
        }
        JclParameters.putAll(jobParameters, ctx.jobKeywordParameter(),
                lines.salvagedAt(lines.line(ctx)));
        for (JCLParser.JobKeywordParameterContext parm : ctx.jobKeywordParameter()) {
            if (parm.jobParmCOND() != null) {
                jobCondition = parm.jobParmCOND().getText();
            }
        }
    }

    /** JOBLIB: a DD of the job rather than of a step, with its own concatenation. */
    void joblib(JCLParser.JoblibStatementContext ctx) {
        joblibName = written(ctx.JOBLIB()) ? ctx.JOBLIB().getText() : JOBLIB;
        addJoblib(ctx, joblibName, 0, joblibParameters(ctx.joblibParameter(), lines.line(ctx)));
    }

    void joblibConcatenation(JCLParser.JoblibConcatenationContext ctx) {
        if (joblibName == null) {
            lines.skip(ctx);
            return;
        }
        addJoblib(ctx, joblibName, joblib.size(),
                joblibParameters(ctx.joblibParameter(), lines.line(ctx)));
    }

    /** SYSCHK: the job-level checkpoint data set a RESTART= rerun reads. */
    void syschk(JCLParser.SyschkStatementContext ctx) {
        if (recovered(ctx)) {
            lines.skip(ctx);
            return;
        }
        lines.modelled(ctx);
        Map<String, String> parameters = new LinkedHashMap<>();
        JclParameters.putAll(parameters, ctx.syschkParameter(), lines.salvagedAt(lines.line(ctx)));
        syschk = new RawDd(written(ctx.SYSCHK()) ? ctx.SYSCHK().getText() : SYSCHK, parameters,
                List.of(), 0, lines.line(ctx));
    }

    /** OUTPUT statement: its parameters by the name in its own name field. */
    void output(JCLParser.OutputStatementContext ctx) {
        if (!written(ctx.OUTPUT())) {
            lines.skip(ctx);
            return;
        }
        lines.modelled(ctx);
        Map<String, String> parameters = new LinkedHashMap<>();
        for (JCLParser.OutputStatementParameterContext parm : ctx.outputStatementParameter()) {
            JclParameters.put(parameters, parm);
        }
        String name = ctx.NAME_FIELD() == null ? "" : ctx.NAME_FIELD().getText();
        outputStatements.put(name.isBlank() ? "OUTPUT$" + (outputStatements.size() + 1) : name,
                parameters);
    }

    /** JCLLIB ORDER=(lib,lib): recorded as written. Member lookup is the caller's business. */
    void jcllib(JCLParser.JcllibStatementContext ctx) {
        lines.modelled(ctx);
        if (ctx.singleOrMultipleValue() == null) {
            return;
        }
        String value = ctx.singleOrMultipleValue().getText();
        for (String library : value.replaceAll("^\\(|\\)$", "").split(",")) {
            if (!library.isBlank()) {
                jcllib.add(library);
            }
        }
    }

    private void addJoblib(ParserRuleContext ctx, String ddName, int concatIndex,
            Map<String, String> parameters) {
        if (recovered(ctx)) {
            lines.skip(ctx);
            return;
        }
        lines.modelled(ctx);
        joblib.add(new RawDd(ddName, parameters, List.of(), concatIndex, lines.line(ctx)));
    }

    private Map<String, String> joblibParameters(
            List<JCLParser.JoblibParameterContext> parameters, int line) {
        Map<String, String> written = new LinkedHashMap<>();
        JclParameters.putAll(written, parameters, lines.salvagedAt(line));
        return written;
    }

    /** The job read so far with the items given, then nothing open; null when no job is open. */
    RawJob close(List<RawItem> items) {
        if (jobName == null) {
            return null;
        }
        RawJob job = new RawJob(jobName, jobCondition, new LinkedHashMap<>(jobParameters),
                List.copyOf(joblib), syschk, new LinkedHashMap<>(outputStatements),
                List.copyOf(jcllib), List.copyOf(items), jobLine);
        joblib.clear();
        outputStatements.clear();
        // A JCLLIB ORDER is the library order of the job it stands in, and the job that follows
        // orders its own.
        jcllib.clear();
        jobName = null;
        jobCondition = null;
        jobParameters = new LinkedHashMap<>();
        joblibName = null;
        syschk = null;
        return job;
    }
}
