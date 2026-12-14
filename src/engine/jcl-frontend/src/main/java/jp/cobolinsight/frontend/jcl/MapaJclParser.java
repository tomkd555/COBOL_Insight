package jp.cobolinsight.frontend.jcl;

import jp.cobolinsight.frontend.jcl.SourceWalk.Walk;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jp.cobolinsight.core.finding.Finding;
import jp.cobolinsight.core.finding.FindingLevel;
import jp.cobolinsight.core.jcl.JclDdStatement;
import jp.cobolinsight.core.jcl.JclJobModel;
import jp.cobolinsight.core.jcl.JclReferbackMiss;
import jp.cobolinsight.core.jcl.JclStep;
import jp.cobolinsight.core.source.DecodedSource;
import jp.cobolinsight.core.source.SourcePosition;
import jp.cobolinsight.core.spi.JclMemberResolver;
import jp.cobolinsight.core.spi.JclParser;
import jp.cobolinsight.core.spi.ParseOutcome;
import jp.cobolinsight.frontend.jcl.RawJcl.RawJob;
import jp.cobolinsight.frontend.jcl.JclStatements.Kind;
import jp.cobolinsight.frontend.jcl.JclStatements.Statement;
import jp.cobolinsight.frontend.jcl.instream.InStreamFacts;

import static jp.cobolinsight.frontend.jcl.MarkerRestore.restore;
import static jp.cobolinsight.frontend.jcl.MarkerRestore.restoreDds;
import static jp.cobolinsight.frontend.jcl.MarkerRestore.restoreMembers;
import static jp.cobolinsight.frontend.jcl.MarkerRestore.restoreOutputStatements;
import static jp.cobolinsight.frontend.jcl.MarkerRestore.restoreOverrides;
import static jp.cobolinsight.frontend.jcl.MarkerRestore.restoreReferbacks;
import static jp.cobolinsight.frontend.jcl.MarkerRestore.restoreValues;
import static jp.cobolinsight.frontend.jcl.SourceWalk.walk;

/**
 * {@link JclParser} over the MAPA grammars, driving {@link JclModelListener}.
 *
 * <p>The source is parsed as it stands, so every line number is a line of the file the statement
 * was written in. A step of an expanded PROC keeps the line of its own EXEC statement inside the
 * PROC (for a catalogued PROC, in the PROC's file, which the step's position then names); the line
 * of the invoking EXEC is carried by the PROC call step itself, which precedes it in the model.
 *
 * <p>PROC steps are flattened onto the job's step list: the call step (execKind=PROC) first, then
 * the expanded steps named "call step name.PROC step name".
 *
 * <p>Two paths lead to the same model. A file is first read whole, which is what the grammar is
 * written for. When the parser reports a syntax error, or when a statement {@link JclStatements}
 * found has no row in the model, the file is read again statement by statement
 * ({@link JclSegmentedParse}): the grammar reads a whole file in one rule, so recovery inside it
 * drops the statements around the one it could not read, and reading each statement on its own
 * limits the loss to that statement. Whatever is still unread is reported line by line as
 * {@code jcl-syntax}, so nothing is dropped without a word.
 */
public final class MapaJclParser implements JclParser {

    /**
     * &amp;NAME, with the optional dot that ends the name rather than belonging to the value. A
     * symbol's name opens with a letter or a national character and runs to eight characters at
     * most, so a longer name is no symbol at all and is left alone rather than cut at the eighth.
     */
    private static final Pattern SYMBOL = Pattern.compile("&([A-Z@#$][A-Z0-9@#$]{0,7})\\.?");

    /** {@code (2:1)} after a symbol: a substring of it, which JCL does not substitute. */
    private static final Pattern SUBSTRING = Pattern.compile("\\(\\d+:\\d+\\)");

    /**
     * The symbols z/OS itself sets. None of them is written anywhere in the JCL, so a job that
     * uses one is not missing a SET statement and the symbol is not reported as unresolved.
     */
    static final Set<String> SYSTEM_SYMBOLS = Set.of(
            "&SYSUID", "&SYSDATE", "&SYSTIME", "&SYSNAME", "&SYSCLONE", "&SYSPLEX", "&SYSJOBNM",
            "&SYSR1", "&LYYMMDD", "&LYR4", "&LMON", "&LDAY", "&LHR", "&LMIN", "&LSEC", "&YYMMDD",
            "&YR4", "&MON", "&DAY", "&HR", "&MIN", "&SEC", "&JDAY", "&WDAY", "&SYSSYMR",
            "&SYSALVL", "&SYSNUM");

    /** The EXEC parameter whose value a step keeps apart, so a rule need not cut it out again. */
    static final String PARM = "PARM";

    /** The EXEC parameter a step's condition is read from. */
    static final String COND = "COND";

    /**
     * The EXEC keywords a PROC call may write over its PROC's own, which is the list the grammar's
     * {@code execParameterOverrides} rule holds. A keyword outside it that stands unqualified on a
     * PROC call is a symbolic argument of the PROC and no override at all.
     */
    static final Set<String> OVERRIDABLE_KEYWORDS = Set.of("ACCT", "ADDRSPC", "COND",
            "DYNAMNBR", "PARM", "PERFORM", "RD", "REGION", "REGIONX", "TIME");

    /** Guards against a PROC that invokes itself, directly or through another. */
    static final int MAX_PROC_DEPTH = 8;

    /**
     * Whether the last source this instance parsed fell back to reading statement by statement.
     * Only the test that compares the two paths reads it, and it reads it for one file at a time;
     * nothing in the engine branches on it.
     */
    private boolean segmented;

    @Override
    public ParseOutcome<List<JclJobModel>> parse(DecodedSource source, JclMemberResolver members) {
        return parse(source, members, false);
    }

    /** Whether the source last parsed was read statement by statement rather than whole. */
    boolean segmented() {
        return segmented;
    }

    /** Parses with the fast path skipped, which is how the two paths are compared in a test. */
    ParseOutcome<List<JclJobModel>> parse(DecodedSource source, JclMemberResolver members,
            boolean forceSegmented) {
        SchedulerMarkers markers = new SchedulerMarkers();
        Walk walk;
        try {
            walk = walk(source.text(), source.path(), markers, forceSegmented);
            segmented = walk.segmented();
        } catch (RuntimeException e) {
            return ParseOutcome.failure(Finding.parseFailure(
                    SourcePosition.fileStart(source.path()),
                    source.path() + " の JCL を解析できませんでした。予期しない内部エラーです（"
                            + e.getClass().getSimpleName() + "）。"));
        }
        JclModelListener listener = walk.listener();
        if (listener.jobs().isEmpty()) {
            return ParseOutcome.failure(Finding.parseFailure(
                    SourcePosition.fileStart(source.path()),
                    source.path() + " に JOB 文が見つかりません。"));
        }
        List<JclJobModel> jobs = new ArrayList<>();
        // One cache of walked members for the whole file: a member two jobs name is read once, and
        // its own diagnostics are attached to the first job that reached it.
        Map<String, Walk> loaded = new LinkedHashMap<>();
        List<RawJob> raw = listener.jobs();
        for (int at = 0; at < raw.size(); at++) {
            RawJob job = raw.get(at);
            Expansion expansion = new Expansion(members, markers, forceSegmented, loaded);
            // One scope for the whole job. The steps are expanded first, because an INCLUDE member
            // a step names may hold the SET statement that gives a job-level parameter its value.
            Map<String, String> scope = new LinkedHashMap<>(listener.symbols());
            List<JclStep> steps = restore(markers, expansion.expandItems(job.items(), "",
                    listener.sourceFile(), scope, listener.procs(), 0));
            List<JclDdStatement> joblib = restoreDds(markers,
                    expansion.ddStatements(job.joblib(), source.path(), scope));
            Optional<JclDdStatement> syschk = Optional.ofNullable(job.syschk())
                    .map(dd -> expansion.ddStatements(List.of(dd), source.path(), scope).get(0))
                    .map(dd -> restoreDds(markers, List.of(dd)).get(0));
            List<JclReferbackMiss> referbacks = new ArrayList<>();
            Referbacks.Resolved resolved =
                    Referbacks.resolve(jobLevel(joblib, syschk), steps, referbacks);
            steps = InStreamFacts.readCards(resolved.steps());
            // The file's own diagnostics belong to the file, so they are carried by its first job
            // rather than repeated under every job the file holds.
            List<Finding> diagnostics =
                    new ArrayList<>(jobs.isEmpty() ? walk.findings() : List.of());
            diagnostics.addAll(expansion.diagnostics());
            diagnostics.sort(Comparator.comparing((Finding f) -> f.location().file())
                    .thenComparingInt(f -> f.location().line())
                    .thenComparingInt(f -> f.location().column()));
            // The first job of a file takes the cards written before any JOB statement with it;
            // every other job takes the cards written from its own JOB statement onwards.
            int from = at == 0 ? 0 : job.line();
            int to = at + 1 < raw.size() ? raw.get(at + 1).line() : Integer.MAX_VALUE;
            // Every field is resolved before the model is built, because resolving one may meet a
            // symbol nothing answers and the list of those has to be complete when it is read.
            List<String> jcllib = job.jcllib().stream()
                    .map(library -> expansion.resolve(library, scope)).map(markers::restore)
                    .toList();
            Map<String, String> parameters =
                    restoreValues(markers, expansion.resolveValues(job.parameters(), scope));
            Map<String, Map<String, String>> outputStatements = restoreOutputStatements(markers,
                    expansion.resolveOutputStatements(job.outputStatements(), scope));
            jobs.add(new JclJobModel(markers.restore(job.name()), source.path(),
                    Optional.ofNullable(job.condition()).map(markers::restore), steps, diagnostics,
                    expansion.members(), jcllib, markers.variables(), parameters,
                    resolved.jobLevel().subList(0, joblib.size()),
                    syschk.map(dd -> resolved.jobLevel().get(joblib.size())),
                    jes2Cards(walk.statements(), from, to), expansion.unresolvedSymbols(),
                    outputStatements,
                    restoreOverrides(markers, expansion.unresolvedOverrides()),
                    restoreReferbacks(markers, referbacks),
                    restoreMembers(markers, expansion.missingMembers()),
                    new SourcePosition(source.path(), Math.max(1, job.line()), 1,
                            SourcePosition.UNKNOWN_BYTE_OFFSET)));
        }
        return ParseOutcome.success(jobs);
    }

    /** The DD statements the job owns, JOBLIB first and SYSCHK after it, as one list to resolve. */
    private static List<JclDdStatement> jobLevel(List<JclDdStatement> joblib,
            Optional<JclDdStatement> syschk) {
        List<JclDdStatement> all = new ArrayList<>(joblib);
        syschk.ifPresent(all::add);
        return all;
    }

    /** The JECL cards written between those two lines, as the author wrote them. */
    private static List<String> jes2Cards(List<Statement> statements, int from, int to) {
        List<String> cards = new ArrayList<>();
        for (Statement statement : statements) {
            if (statement.kind() == Kind.JECL && !statement.isDelimiter()
                    && statement.line() >= from && statement.line() < to) {
                cards.add(statement.text());
            }
        }
        return cards;
    }

    /**
     * Whether the source is a member rather than a job. The statement map decides it, so a member
     * the grammar cannot read whole — an INCLUDE member of DD statements alone, which no rule of
     * the grammar accepts on its own — is still a member and not a job that failed.
     */
    @Override
    public boolean isMember(DecodedSource source) {
        List<Statement> statements = JclStatements.of(source.text());
        return statements.stream().noneMatch(s -> s.kind() == Kind.JOB)
                && statements.stream().anyMatch(Statement::isJclStatement);
    }

    @Override
    public List<Finding> diagnose(DecodedSource source) {
        try {
            return walk(source.text(), source.path(), new SchedulerMarkers(), false).findings();
        } catch (RuntimeException e) {
            return List.of(Finding.parseFailure(SourcePosition.fileStart(source.path()),
                    source.path() + " の JCL を解析できませんでした。予期しない内部エラーです（"
                            + e.getClass().getSimpleName() + "）。"));
        }
    }

    /** One note about the source, at the line it belongs to. */
    static Finding diagnostic(String path, int line, String message) {
        return Finding.of(Finding.JCL_SYNTAX_RULE_ID, FindingLevel.WARNING, message,
                new SourcePosition(path, Math.max(1, line), 1,
                        SourcePosition.UNKNOWN_BYTE_OFFSET));
    }

    /**
     * Replaces {@code &NAME} and {@code &NAME.} with the value the scope holds. A symbol the scope
     * does not know is left as written, and {@code &&NAME} is a deferred system symbol, not ours.
     */
    static String resolveSymbols(String text, Map<String, String> scope) {
        return resolveSymbols(text, scope, null);
    }

    /**
     * The same, telling {@code unresolved} the name of every symbol the scope does not know. A
     * substring of a symbol ({@code &SYSCLONE(2:1)}) is left alone: JCL substitutes it at run time
     * and the scope has no way to cut it.
     */
    static String resolveSymbols(String text, Map<String, String> scope,
            Consumer<String> unresolved) {
        if (text == null || text.indexOf('&') < 0) {
            return text;
        }
        Matcher matcher = SYMBOL.matcher(text);
        StringBuilder out = new StringBuilder();
        int copied = 0;
        while (matcher.find()) {
            if (matcher.start() > 0 && text.charAt(matcher.start() - 1) == '&'
                    || substringed(text, matcher.end()) || nameCharAt(text, matcher.end(1))) {
                continue;
            }
            String value = scope.get(matcher.group(1));
            if (value == null) {
                if (unresolved != null) {
                    unresolved.accept(matcher.group(1));
                }
                continue;
            }
            out.append(text, copied, matcher.start()).append(value);
            copied = matcher.end();
        }
        return out.append(text, copied, text.length()).toString();
    }

    /** Whether a substring notation stands where the symbol ends. */
    private static boolean substringed(String text, int at) {
        Matcher matcher = SUBSTRING.matcher(text);
        return matcher.find(at) && matcher.start() == at;
    }

    /**
     * Whether a character that may stand inside a symbol's name stands at that offset. Where one
     * does after the eighth character of a match, the name is longer than JCL allows a symbol's to
     * be, and what stands there is not a symbol whose first eight characters happen to be known.
     */
    private static boolean nameCharAt(String text, int at) {
        if (at < 0 || at >= text.length()) {
            return false;
        }
        char c = text.charAt(at);
        return Character.isLetterOrDigit(c) || c == '@' || c == '#' || c == '$';
    }
}
