package jp.cobolinsight.frontend.jcl;

import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.tree.ParseTreeWalker;

import jp.cobolinsight.core.finding.Finding;
import jp.cobolinsight.core.finding.FindingLevel;
import jp.cobolinsight.core.source.SourcePosition;
import jp.cobolinsight.frontend.jcl.JclSegmentedParse.Salvaged;
import jp.cobolinsight.frontend.jcl.JclSegmentedParse.Unread;
import jp.cobolinsight.frontend.jcl.JclStatements.Kind;
import jp.cobolinsight.frontend.jcl.JclStatements.Statement;
import jp.cobolinsight.frontend.jcl.gen.JCLLexer;
import jp.cobolinsight.frontend.jcl.gen.JCLParser;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static jp.cobolinsight.frontend.jcl.MarkerRestore.restore;
import static jp.cobolinsight.frontend.jcl.MapaJclParser.diagnostic;

/** Walks one JCL source into a listener: whole when the grammar reads it, statement by statement when it does not. */
final class SourceWalk {

    private SourceWalk() {
    }

    /**
     * How many unread statements of one source are reported. Reading a file that is not JCL at all
     * can report one per line, and a hundred lines saying the same thing help nobody.
     */
    private static final int MAX_SYNTAX_DIAGNOSTICS = 50;

    /** How much of an ANTLR message is kept: enough to name the construct that broke. */
    private static final int MAX_MESSAGE_LENGTH = 160;

    /** What the listener said when it refused a statement recovery had left too little of. */
    private static final String NO_VALUE = "名前または値が読み取れません";

    /** What a statement the whole-file parse dropped without a word says for itself. */
    private static final String NO_OPERAND = "オペランドを読み取れません";

    /** The delimiter that ends in-stream data when the DD statement names none. */
    private static final String DEFAULT_DELIMITER = "/*";

    /**
     * One walked source: what the listener collected, what it could not read, and the statements
     * the segmenter found, which is where the JECL cards of the file are read from.
     */
    record Walk(JclModelListener listener, List<Finding> findings, boolean segmented,
            List<Statement> statements) {
    }

    /** Reads one JCL source, whole if the grammar manages and statement by statement if not. */
    static Walk walk(String text, String path, SchedulerMarkers markers,
            boolean forceSegmented) {
        List<Statement> written = JclStatements.of(text);
        SchedulerMarkers.Result prepared = markers.apply(text, path, written);
        // The pre-pass never changes the length of a line, so the statements of the prepared text
        // are the statements of the source with their text rewritten: the map is built once.
        List<Statement> statements = JclStatements.rewritten(written, prepared.text());
        List<Finding> findings = new ArrayList<>(prepared.directives());
        // The in-stream data belongs to the DD statement that opened it, which is the statement
        // before it in the map; both parse paths read it from there rather than from the grammar,
        // because a statement read on its own never meets the data lines under it.
        Map<Integer, List<String>> inStream = JclStatements.inStreamData(written);

        JclModelListener listener = new JclModelListener(path, inStream);
        List<Unread> unread = forceSegmented ? List.of()
                : readWholeFile(prepared.text(), path, listener);
        Set<Salvaged> salvaged = new LinkedHashSet<>();
        boolean readWhole = !forceSegmented && unread.isEmpty()
                && unaccounted(statements, listener).isEmpty()
                && !readDataAsJcl(statements, listener);
        if (!readWhole) {
            listener = new JclModelListener(path, inStream);
            JclSegmentedParse.Outcome outcome =
                    JclSegmentedParse.parse(statements, prepared.text(), path, listener, markers);
            unread = outcome.unread();
            salvaged.addAll(outcome.salvaged());
            listener.finish();
        }
        // A parameter the grammar answered with an errorChars node is a parse success that hides an
        // unread operand, so the walk reports it whichever path read the file.
        salvaged.addAll(listener.salvagedParameters());
        List<Unread> all = new ArrayList<>(unread);
        listener.skippedLines().forEach(line -> all.add(new Unread(line, 1, NO_VALUE)));
        unaccounted(statements, listener).forEach(line -> all.add(new Unread(line, 1, NO_OPERAND)));
        Set<Integer> seen = new LinkedHashSet<>();
        int reported = 0;
        int suppressed = 0;
        int firstSuppressed = 0;
        for (Unread one : all) {
            if (!seen.add(one.line())) {
                continue;
            }
            if (reported < MAX_SYNTAX_DIAGNOSTICS) {
                findings.add(syntaxDiagnostic(path, one.line(), one.column(), one.message()));
                reported++;
            } else {
                suppressed++;
                firstSuppressed = firstSuppressed == 0 ? one.line() : firstSuppressed;
            }
        }
        if (suppressed > 0) {
            findings.add(diagnostic(path, firstSuppressed,
                    "これ以降の " + suppressed + " 文も解析できませんでした。"));
        }
        for (Salvaged one : salvaged) {
            findings.add(diagnostic(path, one.line(), one.line() + " 行の JCL 文のパラメーター "
                    + one.keyword() + (one.removed()
                            ? " を解析できないため、取り除いて解析しました。"
                            : " を解析できませんでした。値は原文のまま保持します。")));
        }
        for (int line : listener.unclosedProcLines()) {
            findings.add(diagnostic(path, line,
                    line + " 行の PROC 文に対応する PEND 文がないため、JOB 文の手前で閉じました。"));
        }
        for (int line : listener.steplessDdLines()) {
            findings.add(diagnostic(path, line, line
                    + " 行の DD 文は、EXEC 文を解析できないため、"
                    + "どのステップにも取り込めませんでした。"));
        }
        for (Statement statement : statements) {
            if (!statement.missingDelimiter().isEmpty()) {
                findings.add(diagnostic(path, statement.line(), statement.line()
                        + (statement.missingDelimiter().equals(DEFAULT_DELIMITER)
                                ? " 行のインストリームデータに区切り行 /* がないまま、"
                                : " 行の DLM に指定した区切り文字 "
                                        + statement.missingDelimiter() + " が現れないまま、")
                        + "ファイルの終わりに達しました。"));
            }
        }
        return new Walk(listener, restored(markers, findings), !readWhole, written);
    }

    /**
     * Every diagnostic with the author's own text put back. A message quotes what the parser read,
     * and what the parser read is the text the pre-pass handed it, so a placeholder would otherwise
     * reach the reader in place of the token or the value that stands in the file.
     */
    static List<Finding> restored(SchedulerMarkers markers, List<Finding> findings) {
        if (markers.isEmpty()) {
            return findings;
        }
        List<Finding> out = new ArrayList<>();
        for (Finding finding : findings) {
            out.add(Finding.of(finding.ruleId(), finding.level(),
                    markers.restore(finding.message()), finding.location()));
        }
        return out;
    }

    /** The whole-file parse: the grammar as it is meant to be used. */
    private static List<Unread> readWholeFile(String text, String path,
            JclModelListener listener) {
        List<Unread> unread = new ArrayList<>();
        JCLLexer lexer = new JCLLexer(CharStreams.fromString(text, path));
        // Lexer errors are recovered from by the lexer itself and MAPA's grammars raise them on
        // input the parser then handles; only parser errors mean a statement was not understood.
        lexer.removeErrorListeners();
        JCLParser parser = new JCLParser(new CommonTokenStream(lexer));
        parser.removeErrorListeners();
        parser.addErrorListener(new BaseErrorListener() {
            @Override
            public void syntaxError(Recognizer<?, ?> recognizer, Object offendingSymbol, int line,
                    int charPositionInLine, String message, RecognitionException e) {
                unread.add(new Unread(line, charPositionInLine + 1, message));
            }
        });
        ParseTreeWalker.DEFAULT.walk(listener, parser.startRule());
        listener.finish();
        return unread;
    }

    /**
     * The statements the model has no row for: what the whole-file parse quietly dropped.
     *
     * <p>The check is line-granular. It asks whether the model holds any row that starts on the
     * statement's line, not whether the row says what the statement says, so a statement read
     * wrongly or in part passes it — a DD whose dataset name the grammar mangled has a row and is
     * counted as read. What the check does catch is a statement with no row at all, which is the
     * loss the whole-file rule causes when recovery inside it gives up on a stretch of the file.
     *
     * <p>Salvaging a parameter narrows the gap from the other side: a statement the grammar
     * refuses whole now enters the model with the parameter it could not read put aside, and that
     * parameter is reported on its own rather than the whole statement being lost.
     */
    private static List<Integer> unaccounted(List<Statement> statements,
            JclModelListener listener) {
        List<Integer> lines = new ArrayList<>();
        for (Statement statement : statements) {
            if (statement.carriesModel() && !listener.modelledLines().contains(statement.line())
                    && !listener.skippedLines().contains(statement.line())) {
                lines.add(statement.line());
            }
        }
        return lines;
    }

    /**
     * Whether the model holds a row on a line the file gives to in-stream data. The other half of
     * the cross-check: a row too many rather than one too few. An XMIT payload and a
     * {@code DD DATA} stream both read as JCL, and the whole-file rule takes them for JCL of this
     * job, so the file goes round again statement by statement, where the segmenter's map says
     * which lines a program reads as its own input.
     */
    private static boolean readDataAsJcl(List<Statement> statements, JclModelListener listener) {
        for (Statement statement : statements) {
            if (statement.kind() != Kind.DATA) {
                continue;
            }
            for (int line = statement.line(); line <= statement.endLine(); line++) {
                if (listener.modelledLines().contains(line)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** One statement the parser could not read, at the line it stands on. */
    private static Finding syntaxDiagnostic(String path, int line, int column, String message) {
        String reason = message.replace("\\n", " ").replace("\\r", " ")
                .replaceAll("\\s+", " ").strip();
        return Finding.of(Finding.JCL_SYNTAX_RULE_ID, FindingLevel.WARNING,
                line + " 行の JCL 文を解析できませんでした（"
                        + SchedulerMarkers.head(reason, MAX_MESSAGE_LENGTH) + "）。",
                new SourcePosition(path, Math.max(1, line), Math.max(1, column),
                        SourcePosition.UNKNOWN_BYTE_OFFSET));
    }
}
