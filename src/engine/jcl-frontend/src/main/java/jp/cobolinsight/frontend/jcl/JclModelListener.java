package jp.cobolinsight.frontend.jcl;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.antlr.v4.runtime.ParserRuleContext;

import jp.cobolinsight.frontend.jcl.JclSegmentedParse.Salvaged;
import jp.cobolinsight.frontend.jcl.RawJcl.RawDd;
import jp.cobolinsight.frontend.jcl.RawJcl.RawInclude;
import jp.cobolinsight.frontend.jcl.RawJcl.RawItem;
import jp.cobolinsight.frontend.jcl.RawJcl.RawJob;
import jp.cobolinsight.frontend.jcl.RawJcl.RawProc;
import jp.cobolinsight.frontend.jcl.RawJcl.RawStep;
import jp.cobolinsight.frontend.jcl.gen.JCLParser;
import jp.cobolinsight.frontend.jcl.gen.JCLParserBaseListener;

import static jp.cobolinsight.frontend.jcl.ContextReads.recovered;
import static jp.cobolinsight.frontend.jcl.ContextReads.written;

/**
 * Collects the raw shape of one JCL source file: the job cards, SET symbols, in-stream PROCs and
 * the ordered items (steps and INCLUDE statements) of each job.
 *
 * <p>Nothing is resolved here. Symbolic parameters are kept verbatim and every line number is the
 * line of the statement in this very file, because a PROC body is expanded per call site and the
 * same statement may end up under several steps.
 *
 * <p>The same instance serves both parse paths. Reading a whole file walks one tree into it;
 * reading statement by statement walks one small tree per statement into it, in source order,
 * with {@link #lineOffset(int)} put back to the line the statement stands on. Everything the
 * listener knows therefore comes from statements arriving in order: a step is held open until the
 * next statement that ends it, and the DD statements between the two belong to it.
 *
 * <p>A file may hold more than one job; each JOB card starts one, and what precedes a JOB card
 * belongs to the job that follows it. Symbols and PROC definitions are shared by every job of the
 * file: a SET or an in-stream PROC written for one job is the best guess available for the next.
 *
 * <p>A SET symbol goes into one map for the whole file, whatever position it was written in and
 * whether or not it stands inside a PROC body. A symbol set twice therefore keeps the last value
 * read rather than the value in force at each step, which is the simplification this listener
 * makes; expanding a PROC per call site already gives each call its own arguments and defaults.
 *
 * <p>Every child context is read through a guard. After a syntax error ANTLR hands the listener a
 * context whose children are missing or fabricated, and a statement that cannot be read whole is
 * skipped with its line recorded rather than turned into half a step.
 */
final class JclModelListener extends JCLParserBaseListener {

    /** The keys the model gives the two positional parameters of the JOB statement. */
    static final String ACCOUNT = "ACCOUNT";
    static final String PROGRAMMER = "PROGRAMMER";

    /** The DD names the job owns rather than a step, which have rules of their own. */
    static final String JOBLIB = "JOBLIB";
    static final String SYSCHK = "SYSCHK";

    private final String sourceFile;
    private final LineBook lines = new LineBook();
    private final IfGuards ifGuards = new IfGuards();
    private final OpenJob openJob = new OpenJob(lines);
    private final ExecSteps execSteps = new ExecSteps(lines, ifGuards);
    private final OpenProc openProc = new OpenProc(lines);
    /** The in-stream data of each DD, by the line its DD statement starts on. */
    private final Map<Integer, List<String>> inStreamData;
    private final Map<String, String> symbols = new LinkedHashMap<>();
    private final Map<String, RawProc> procs = new LinkedHashMap<>();
    private final List<RawItem> items = new ArrayList<>();
    private final List<RawJob> jobs = new ArrayList<>();
    /** DD statements of a member that has no step of its own to hold them. */
    private final List<RawDd> memberDds = new ArrayList<>();
    /** Lines of a DD statement whose own step was never read, which no step can hold. */
    private final List<Integer> steplessDdLines = new ArrayList<>();
    /** Lines of a PROC a JOB card closed, which a PEND statement should have closed instead. */
    private final List<Integer> unclosedProcLines = new ArrayList<>();

    private String lastDdName;
    private int lastConcatIndex;
    /** Whether the EXEC statement of the step being read was refused, so the step has no row. */
    private boolean stepNotRead;
    /** The step being read, held open until the statement that ends it. */
    private RawStep openStep;
    private List<RawDd> openStepDds;
    private List<String> openStepIncludes;

    JclModelListener(String sourceFile) {
        this(sourceFile, Map.of());
    }

    JclModelListener(String sourceFile, Map<Integer, List<String>> inStreamData) {
        this.sourceFile = sourceFile;
        this.inStreamData = inStreamData;
    }

    /** What to add to every line the parser reports, so a statement read alone keeps its place. */
    void lineOffset(int offset) {
        lines.lineOffset(offset);
    }

    String sourceFile() {
        return sourceFile;
    }

    List<RawJob> jobs() {
        return jobs;
    }

    Map<String, String> symbols() {
        return symbols;
    }

    Map<String, RawProc> procs() {
        return procs;
    }

    /** The items of a source with no JOB card: the body of a PROC or an INCLUDE member. */
    List<RawItem> items() {
        return items;
    }

    /** The DD statements of an INCLUDE member, which the calling step takes over. */
    List<RawDd> memberDds() {
        return memberDds;
    }

    /** The DD statements written under an EXEC statement nobody could read. */
    List<Integer> steplessDdLines() {
        return steplessDdLines;
    }

    List<Integer> skippedLines() {
        return lines.skippedLines();
    }

    /** The PROC statements a JOB card closed because no PEND statement did. */
    List<Integer> unclosedProcLines() {
        return unclosedProcLines;
    }

    Set<Integer> modelledLines() {
        return lines.modelledLines();
    }

    /**
     * The PROC of a catalogued procedure file: the one named after the member, or the only one
     * defined in the file when the PROC statement carries no name.
     */
    RawProc procNamed(String name) {
        RawProc named = procs.get(name);
        if (named != null) {
            return named;
        }
        return procs.size() == 1 ? procs.values().iterator().next() : null;
    }

    /** Closes what the end of the file leaves open: a step, a PROC without PEND, and the last job. */
    void finish() {
        closeOpenStep();
        closeOpenProc();
        closeJob();
    }

    /** Closes an open PROC, for a PEND statement read on its own. */
    void pend() {
        closeOpenStep();
        closeOpenProc();
    }

    @Override
    public void exitJobCard(JCLParser.JobCardContext ctx) {
        if (!written(ctx.JOB()) || ctx.jobName() == null || ctx.jobName().getText().isBlank()) {
            // Recovery answers a statement it cannot place by inserting the token the rule wanted.
            // Taking that fabricated JOB card for a job would turn every unreadable statement of
            // the file into a job of its own.
            lines.skip(ctx);
            return;
        }
        closeOpenStep();
        // An in-stream PROC the JOB card runs into was never PENDed. Left open, it would swallow
        // the whole of the job that starts here, so it is closed and its line reported.
        if (openProc.isOpen()) {
            unclosedProcLines.add(openProc.line());
        }
        closeOpenProc();
        closeJob();
        openJob.open(ctx);
    }

    @Override
    public void exitJoblibStatement(JCLParser.JoblibStatementContext ctx) {
        openJob.joblib(ctx);
    }

    @Override
    public void exitJoblibConcatenation(JCLParser.JoblibConcatenationContext ctx) {
        openJob.joblibConcatenation(ctx);
    }

    @Override
    public void exitSyschkStatement(JCLParser.SyschkStatementContext ctx) {
        openJob.syschk(ctx);
    }

    @Override
    public void exitOutputStatement(JCLParser.OutputStatementContext ctx) {
        openJob.output(ctx);
    }

    @Override
    public void exitJcllibStatement(JCLParser.JcllibStatementContext ctx) {
        openJob.jcllib(ctx);
    }

    @Override
    public void exitSetStatement(JCLParser.SetStatementContext ctx) {
        lines.modelled(ctx);
        for (JCLParser.SetOperationContext operation : ctx.setOperation()) {
            if (operation.SET_PARM_NAME() == null) {
                lines.skip(operation);
                continue;
            }
            String value = operation.keywordOrSymbolic() == null
                    ? "" : operation.keywordOrSymbolic().getText();
            symbols.put(operation.SET_PARM_NAME().getText(),
                    MapaJclParser.resolveSymbols(value, symbols));
        }
    }

    @Override
    public void exitProcStatement(JCLParser.ProcStatementContext ctx) {
        closeOpenStep();
        closeOpenProc();
        lines.modelled(ctx);
        stepNotRead = false;
        openProc.open(ctx);
    }

    @Override
    public void exitPendStatement(JCLParser.PendStatementContext ctx) {
        pend();
    }

    /**
     * A step inside IF ... THEN ... ELSE ... ENDIF runs on the condition the IF states, which is
     * as much a guard on the preceding steps' outcome as a COND parameter is. The whole nest
     * guards the step, so the condition is every enclosing IF joined by one blank, outermost
     * first, and each of them ends in THEN or in ELSE according to the branch the step stands in.
     */
    @Override
    public void enterIfStatement(JCLParser.IfStatementContext ctx) {
        ifGuards.enter(ctx);
    }

    /** An IF statement the parser could not read, whose test the model states as unread. */
    void unreadableIf() {
        ifGuards.unreadable();
    }

    /** The ELSE branch of the innermost IF: the same test, holding when it does not. */
    @Override
    public void exitElseStatement(JCLParser.ElseStatementContext ctx) {
        ifGuards.toElse();
    }

    @Override
    public void exitEndifStatement(JCLParser.EndifStatementContext ctx) {
        ifGuards.close();
    }

    /**
     * An INCLUDE after an EXEC contributes DD statements to that step; one at job or PROC level
     * contributes items. The grammar makes the first a child of the step, and reading statement by
     * statement puts it inside the step that is still open, so both paths agree.
     */
    @Override
    public void exitIncludeStatement(JCLParser.IncludeStatementContext ctx) {
        if (!written(ctx.INCLUDE()) || ctx.keywordOrSymbolic() == null
                || ctx.keywordOrSymbolic().getText().isBlank()) {
            lines.skip(ctx);
            return;
        }
        lines.modelled(ctx);
        if (openStep != null) {
            openStepIncludes.add(ctx.keywordOrSymbolic().getText());
            return;
        }
        add(new RawInclude(ctx.keywordOrSymbolic().getText(), lines.line(ctx)));
    }

    /** The EXEC statement opens a step; the DD statements that follow it are its own. */
    @Override
    public void enterJclStep(JCLParser.JclStepContext ctx) {
        JCLParser.ExecStatementContext exec = ctx.execStatement();
        RawStep step = exec == null ? null : execSteps.execStep(exec);
        closeOpenStep();
        if (step == null) {
            stepNotRead = true;
            lines.skip(ctx);
            return;
        }
        lines.modelled(exec);
        stepNotRead = false;
        openStep = step;
        openStepDds = new ArrayList<>();
        openStepIncludes = new ArrayList<>();
        lastDdName = null;
    }

    /** An EXEC statement the parser could not read, whose step therefore holds no DD statement. */
    void unreadableStep() {
        closeOpenStep();
        stepNotRead = true;
    }

    @Override
    public void exitDdStatement(JCLParser.DdStatementContext ctx) {
        if (!written(ctx.DD()) || ctx.ddName() == null || ctx.ddName().getText().isBlank()) {
            ddNotRead();
            lines.skip(ctx);
            return;
        }
        lastDdName = ctx.ddName().getText();
        lastConcatIndex = 0;
        addDd(ctx, lastDdName, 0, ctx.ddParameter());
    }

    /**
     * A DD statement that produced no row, so nothing is concatenated to it. The nameless DD
     * statements written under it name no DD of this model and are reported rather than filed
     * under the DD before it, which is the last one that did produce a row.
     */
    void ddNotRead() {
        lastDdName = null;
        lastConcatIndex = 0;
    }

    /** A DD written under another DD of the same name: one entry of a concatenation. */
    @Override
    public void exitDdStatementConcatenation(JCLParser.DdStatementConcatenationContext ctx) {
        if (!written(ctx.DD()) || lastDdName == null) {
            lines.skip(ctx);
            return;
        }
        addDd(ctx, lastDdName, ++lastConcatIndex, ctx.ddParameter());
    }

    private void addDd(ParserRuleContext ctx, String ddName, int concatIndex,
            List<JCLParser.DdParameterContext> parameters) {
        if (recovered(ctx)) {
            // A context recovery had a hand in carries the tokens the parser invented
            // (<missing RPAREN>) as well as what was written; a dataset name made of both is
            // worse than none, so the statement is reported rather than half read.
            ddNotRead();
            lines.skip(ctx);
            return;
        }
        lines.modelled(ctx);
        if (openStep == null && stepNotRead) {
            // The EXEC statement this DD belongs to was refused, so there is no step to hold it
            // and it is none of the DD statements an INCLUDE member lends its caller. The row is
            // reported rather than filed where nothing would ever read it.
            steplessDdLines.add(lines.line(ctx));
            return;
        }
        Map<String, String> written = new LinkedHashMap<>();
        JclParameters.putAll(written, parameters, lines.salvagedAt(lines.line(ctx)));
        RawDd dd = new RawDd(ddName, written, inStreamAt(lines.line(ctx)), concatIndex, lines.line(ctx));
        (openStep == null ? memberDds : openStepDds).add(dd);
    }

    /** The parameters this walk kept whole because nothing read them apart. */
    List<Salvaged> salvagedParameters() {
        return lines.salvagedParameters();
    }

    /** The in-stream data of the DD written on that line, verbatim and without its delimiter. */
    private List<String> inStreamAt(int line) {
        return inStreamData.getOrDefault(line, List.of());
    }

    private void add(RawItem item) {
        (openProc.items() == null ? items : openProc.items()).add(item);
    }

    void closeOpenStep() {
        if (openStep == null) {
            return;
        }
        add(new RawStep(openStep.name(), openStep.execPgm(), openStep.target(),
                openStep.condition(), openStep.procArguments(), openStep.parameters(),
                List.copyOf(openStepDds), List.copyOf(openStepIncludes), openStep.line()));
        openStep = null;
        openStepDds = null;
        openStepIncludes = null;
        lastDdName = null;
        lastConcatIndex = 0;
    }

    void closeJob() {
        RawJob job = openJob.close(items);
        if (job == null) {
            return;
        }
        jobs.add(job);
        items.clear();
        // An IF the job left open guards nothing in the job that follows.
        ifGuards.clear();
        stepNotRead = false;
    }

    void closeOpenProc() {
        RawProc proc = openProc.close(sourceFile);
        if (proc != null) {
            procs.put(proc.name(), proc);
        }
    }

}
