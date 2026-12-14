package jp.cobolinsight.transpile.proc;

import jp.cobolinsight.core.semantic.EmbeddedBlock;
import jp.cobolinsight.core.semantic.ProcedureNames;
import jp.cobolinsight.core.semantic.CompoundStatement;
import jp.cobolinsight.core.semantic.SimpleStatement;
import jp.cobolinsight.core.source.SourceRange;
import jp.cobolinsight.transpile.emit.Identifiers;
import jp.cobolinsight.transpile.emit.Literals;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import static jp.cobolinsight.transpile.proc.EmbeddedStubs.cicsCommand;
import static jp.cobolinsight.transpile.proc.EmbeddedStubs.operandSuffix;
import static jp.cobolinsight.transpile.proc.EmbeddedStubs.sqlCommand;
import static jp.cobolinsight.transpile.proc.OperandTokens.count;
import static jp.cobolinsight.transpile.proc.OperandTokens.indexOfAnyKeyword;
import static jp.cobolinsight.transpile.proc.OperandTokens.indexOfKeyword;
import static jp.cobolinsight.transpile.proc.OperandTokens.one;
import static jp.cobolinsight.transpile.proc.OperandTokens.splitTokens;
import static jp.cobolinsight.transpile.proc.OperandTokens.stripFirstWord;
import static jp.cobolinsight.transpile.proc.OperandTokens.untranslated;

/**
 * A lightweight tokenizer that re-parses {@code SimpleStatement.text} per verb to obtain operands.
 * Since the semantic model holds only the verb and the full text, this extracts the receiving,
 * sending, and condition parts of MOVE/COMPUTE/ADD/DISPLAY/CALL/PERFORM and similar statements by
 * lexical analysis, resolves them via {@link ProgramSymbols}, and maps them into the {@link ProcStmt}
 * intermediate representation. Syntax that cannot be interpreted falls back to a verbatim-comment
 * {@link ProcStmt.Untranslated} and is surfaced with a note.
 */
public final class OperandParser {

    private static final String NOTE_FILE_IO = "ファイル I/O は実行時ファイルモデルを持たないため注記のみ";
    private static final String NOTE_STRING = "文字列操作(STRING/INSPECT 等)は逐語コメントのみ";
    private static final String NOTE_CALL = "BY REFERENCE 渡し。プログラム間の実呼出・値渡しは模擬しない";
    /** The note of a THRU whose range the model does not resolve: its two ends are called. */
    private static final String NOTE_THRU = "THRU 範囲は端点を順次呼出(中間段落は省略)";
    /** The note of a THRU end that resolves to no procedure, or to one ahead of the target. */
    private static final String NOTE_TARGET_ONLY =
            "THRU の終端が解決できないか対象より前にあるため、対象の段落だけを呼出";
    /** The note of a range a GO TO inside it keeps from being run as COBOL runs it. */
    private static final String NOTE_GOTO_IN_RANGE =
            "THRU 範囲内の GO TO は再現していない(範囲の段落を順に呼出)";

    /**
     * The notes on how a PERFORM runs its THRU range that the generated code states in a
     * comment beside the call, besides the line map.
     */
    static final List<String> PERFORM_NOTES =
            List.of(NOTE_THRU, NOTE_TARGET_ONLY, NOTE_GOTO_IN_RANGE);

    private final ProgramSymbols symbols;
    private final Map<SourceRange, EmbeddedBlock> embeddedByRange;
    private final SourceSlicer slicer;
    private final MethodNames methods;
    private final ConditionParser conditions;
    private final ArithmeticStatements arithmetic;

    public OperandParser(ProgramSymbols symbols, Map<SourceRange, EmbeddedBlock> embeddedByRange,
            SourceSlicer slicer, MethodNames methods) {
        this.symbols = symbols;
        this.embeddedByRange = embeddedByRange;
        this.slicer = slicer;
        this.methods = methods;
        this.conditions = new ConditionParser(this, symbols, slicer);
        this.arithmetic = new ArithmeticStatements(this);
    }

    /**
     * How a PERFORM runs a THRU range of two procedures or more: the method that runs the whole
     * range as one, or {@code unreproduced} when a GO TO inside the range keeps it from becoming
     * one; null when calling the procedures one by one runs the range as COBOL does.
     */
    record RangeCall(String method, boolean unreproduced) {
    }

    /** Gives the {@link RangeCall} of a range; set by {@link ProcedureModelBuilder}. */
    private Function<ProcedureNames.Range, RangeCall> rangeCalls = range -> null;

    void rangeCalls(Function<ProcedureNames.Range, RangeCall> value) {
        this.rangeCalls = value;
    }

    public List<ProcStmt> parseSimple(SimpleStatement s) {
        String verb = s.verb().toUpperCase(Locale.ROOT);
        SourceRange range = s.range();
        return switch (verb) {
            case "MOVE" -> parseMove(s.text(), range);
            case "ADD" -> arithmetic.parseAdd(s.text(), range);
            case "COMPUTE" -> arithmetic.parseCompute(s.text(), range);
            case "DISPLAY" -> parseDisplay(s.text(), range);
            case "CALL" -> parseCall(s.text(), range);
            case "PERFORM" -> parsePerform(s, range);
            case "STOP" -> one(new ProcStmt.Return("STOP RUN", range, ""));
            case "GOBACK" -> one(new ProcStmt.Return("GOBACK", range, ""));
            case "EXIT" -> one(s.text().toUpperCase(Locale.ROOT).contains("PROGRAM")
                    ? new ProcStmt.Return("EXIT PROGRAM", range, "")
                    : new ProcStmt.NoOp("EXIT", range, ""));
            case "CONTINUE" -> one(new ProcStmt.NoOp("CONTINUE", range, ""));
            case "OPEN", "CLOSE", "READ", "WRITE", "REWRITE", "DELETE", "START" ->
                    untranslated(s.text(), range, NOTE_FILE_IO);
            case "STRING", "UNSTRING", "INSPECT" -> untranslated(s.text(), range, NOTE_STRING);
            case "EXEC SQL", "EXEC CICS" -> embeddedStub(s);
            case "ACCEPT" -> untranslated(s.text(), range, "ACCEPT(入力)は未対応");
            case "INITIALIZE" -> untranslated(s.text(), range, "INITIALIZE は未対応");
            case "SET" -> untranslated(s.text(), range, "SET は未対応");
            default -> untranslated(s.text(), range, "未対応の文(" + verb + ")");
        };
    }

    /**
     * Maps EXEC SQL / EXEC CICS to a note stub. Joins the {@link EmbeddedBlock} keyed by range to
     * obtain the command name and operands. The original text is recovered via {@link SourceSlicer};
     * when it is unavailable, the semantic model's normalized text is used instead.
     */
    private List<ProcStmt> embeddedStub(SimpleStatement s) {
        EmbeddedBlock block = embeddedByRange == null ? null : embeddedByRange.get(s.range());
        List<String> cobolLines = slicer != null ? slicer.rawLinesOf(s.range())
                : List.of(s.text().trim());
        String command;
        String note;
        if (block != null && block.kind().isCics()) {
            command = "EXEC CICS " + cicsCommand(block);
            note = command + " は直訳不能" + operandSuffix(block.operands());
        } else if (block != null) {
            command = "EXEC SQL " + sqlCommand(block.text());
            note = command + " は直訳不能";
        } else {
            command = s.verb().toUpperCase(Locale.ROOT).startsWith("EXEC CICS")
                    ? "EXEC CICS" : "EXEC SQL";
            note = command + " は直訳不能";
        }
        return one(new ProcStmt.EmbeddedStub(command, cobolLines, s.range(), note));
    }

    private List<ProcStmt> parseMove(String text, SourceRange range) {
        List<String> toks = splitTokens(stripFirstWord(text));
        int toIdx = indexOfKeyword(toks, "TO");
        // Only interprets the form where the sending item is a single word immediately followed by
        // TO. Everything after TO is treated as a list of receiving items, and one assignment
        // statement is generated per receiving item.
        if (toIdx != 1 || toks.size() <= toIdx + 1) {
            return untranslated(text, range, "MOVE の構文を解釈できない(集団/CORR/参照修正)");
        }
        Optional<PExpr> src = parseOperand(toks.get(0));
        if (src.isEmpty()) {
            return untranslated(text, range, "MOVE 送信項目が集団または未解決");
        }
        List<ProcStmt> result = new ArrayList<>();
        for (int i = toIdx + 1; i < toks.size(); i++) {
            Optional<PExpr> target = parseOperand(toks.get(i));
            if (target.isEmpty() || !(target.get() instanceof PExpr.Ref ref)) {
                return untranslated(text, range, "MOVE 受信項目が集団または未解決");
            }
            result.add(new ProcStmt.Assign(ref, src.get(), range, moveNote(toks.get(0))));
        }
        return result;
    }

    private static String moveNote(String srcToken) {
        String upper = srcToken.trim().toUpperCase(Locale.ROOT);
        return switch (upper) {
            case "SPACE", "SPACES" -> "SPACES を半角空白1文字へ簡約";
            default -> "";
        };
    }

    private List<ProcStmt> parseDisplay(String text, SourceRange range) {
        List<String> toks = splitTokens(stripFirstWord(text));
        List<PExpr> operands = new ArrayList<>();
        String note = "";
        for (String tok : toks) {
            if (tok.equalsIgnoreCase("UPON") || tok.equalsIgnoreCase("WITH")) {
                note = "DISPLAY の UPON/WITH 句は省略";
                break;
            }
            Optional<PExpr> operand = parseOperand(tok);
            if (operand.isPresent()) {
                operands.add(operand.get());
            } else {
                operands.add(new PExpr.Lit(tok, true));
                note = "一部オペランドを未解決のまま文字列化";
            }
        }
        return one(new ProcStmt.Display(operands, range, note));
    }

    private List<ProcStmt> parseCall(String text, SourceRange range) {
        List<String> toks = splitTokens(stripFirstWord(text));
        if (toks.isEmpty()) {
            return untranslated(text, range, "CALL の対象を解釈できない");
        }
        String targetToken = toks.get(0);
        String target = Literals.isQuoted(targetToken) ? Literals.unquote(targetToken) : targetToken;
        List<String> argNames = new ArrayList<>();
        int usingIdx = indexOfKeyword(toks, "USING");
        if (usingIdx >= 0) {
            for (int i = usingIdx + 1; i < toks.size(); i++) {
                String tok = toks.get(i);
                if (tok.equalsIgnoreCase("BY") || tok.equalsIgnoreCase("REFERENCE")
                        || tok.equalsIgnoreCase("CONTENT") || tok.equalsIgnoreCase("VALUE")) {
                    continue;
                }
                argNames.add(tok);
            }
        }
        return one(new ProcStmt.CallProgram(target, argNames, range, NOTE_CALL));
    }

    /**
     * An out-of-line PERFORM. It calls the method of every procedure of its range, in written
     * order, as {@link MethodNames} resolves them. A PERFORM the model holds no relation for calls
     * the methods spelled as written, the two ends of a THRU with a note. An UNTIL, VARYING or
     * TIMES loop runs the same calls a PERFORM without them makes.
     */
    private List<ProcStmt> parsePerform(SimpleStatement s, SourceRange range) {
        String text = s.text();
        List<String> toks = splitTokens(stripFirstWord(text));
        if (toks.isEmpty()) {
            return untranslated(text, range, "PERFORM の対象を解釈できない");
        }
        Optional<List<String>> resolved = methods.performed(s);
        String target = resolved.map(List::getFirst)
                .orElseGet(() -> Identifiers.sanitize(toks.get(0)));
        int varyingIdx = indexOfKeyword(toks, "VARYING");
        int untilIdx = indexOfKeyword(toks, "UNTIL");
        int timesIdx = indexOfKeyword(toks, "TIMES");
        int thruIdx = indexOfAnyKeyword(toks, "THRU", "THROUGH");
        boolean thruWritten = thruIdx >= 0 && thruIdx + 1 < toks.size();
        List<String> called = resolved.orElseGet(() -> thruWritten
                ? List.of(target, Identifiers.sanitize(toks.get(thruIdx + 1)))
                : List.of(target));
        String note = resolved.isEmpty() && called.size() > 1 ? NOTE_THRU
                : resolved.isPresent() && thruWritten && called.size() == 1 ? NOTE_TARGET_ONLY
                : "";
        RangeCall rangeCall = called.size() > 1
                ? methods.range(s).map(rangeCalls).orElse(null) : null;
        if (rangeCall != null && rangeCall.method() != null) {
            called = List.of(rangeCall.method());
        } else if (rangeCall != null && rangeCall.unreproduced()) {
            note = NOTE_GOTO_IN_RANGE;
        }
        String method = called.getFirst();
        ProcStmt call = called.size() > 1
                ? new ProcStmt.PerformThru(called, thruWritten, range, note)
                : new ProcStmt.PerformCall(method, range, note);

        if (varyingIdx >= 0 && untilIdx > varyingIdx) {
            int fromIdx = indexOfKeyword(toks, "FROM");
            int byIdx = indexOfKeyword(toks, "BY");
            if (fromIdx > varyingIdx && byIdx > fromIdx && untilIdx > byIdx) {
                Optional<PExpr> var = parseOperand(toks.get(varyingIdx + 1));
                Optional<PExpr> from = parseOperand(toks.get(fromIdx + 1));
                Optional<PExpr> by = parseOperand(toks.get(byIdx + 1));
                PCond until = conditions.parseCondition(String.join(" ", toks.subList(untilIdx + 1, toks.size())));
                if (var.isPresent() && var.get() instanceof PExpr.Ref varRef && from.isPresent()
                        && by.isPresent()) {
                    List<ProcStmt> body = List.of(call);
                    return one(new ProcStmt.Loop(until, body, varRef, from.get(), by.get(), range,
                            PCond.untranslatableNote(until)));
                }
            }
            return untranslated(text, range, "PERFORM VARYING の被演算子が未解決");
        }
        if (untilIdx >= 0) {
            PCond until = conditions.parseCondition(String.join(" ", toks.subList(untilIdx + 1, toks.size())));
            List<ProcStmt> body = List.of(call);
            return one(new ProcStmt.Loop(until, body, null, null, null, range,
                    PCond.untranslatableNote(until)));
        }
        if (timesIdx >= 1) {
            Optional<PExpr> count = parseOperand(toks.get(timesIdx - 1));
            if (count.isPresent()) {
                return one(new ProcStmt.PerformTimes(called, count.get(), range, note));
            }
            return untranslated(text, range, "PERFORM TIMES の回数が未解決");
        }
        return one(call);
    }

    Optional<PExpr> parseOperand(String rawToken) {
        String token = rawToken.trim();
        if (token.isEmpty()) {
            return Optional.empty();
        }
        if (Literals.isQuoted(token)) {
            return Optional.of(new PExpr.Lit(Literals.unquote(token), true));
        }
        String upper = token.toUpperCase(Locale.ROOT);
        switch (upper) {
            case "ZERO", "ZEROS", "ZEROES" -> {
                return Optional.of(new PExpr.Lit("0", false));
            }
            case "SPACE", "SPACES" -> {
                return Optional.of(new PExpr.Lit(" ", true));
            }
            // Among figurative constants, ones whose byte value depends on the character encoding
            // scheme (EBCDIC/ASCII) would diverge from the original meaning if mapped to a value.
            // Return them as unresolved, so the caller falls back to an untranslated form with a note.
            case "HIGH-VALUE", "HIGH-VALUES", "LOW-VALUE", "LOW-VALUES", "QUOTE", "QUOTES",
                    "NULL", "NULLS" -> {
                return Optional.empty();
            }
            default -> {
                // fall through
            }
        }
        if (token.matches("[+-]?\\d+(\\.\\d+)?")) {
            return Optional.of(new PExpr.Lit(token, false));
        }
        int paren = token.indexOf('(');
        if (paren > 0 && token.endsWith(")")) {
            String name = token.substring(0, paren);
            String inside = token.substring(paren + 1, token.length() - 1);
            Optional<ProgramSymbols.DataSymbol> field = symbols.field(name);
            if (field.isEmpty()) {
                return Optional.empty();
            }
            List<PExpr> subscripts = new ArrayList<>();
            for (String part : inside.trim().split("[,\\s]+")) {
                Optional<PExpr> sub = parseOperand(part);
                if (sub.isEmpty()) {
                    return Optional.empty();
                }
                subscripts.add(sub.get());
            }
            return Optional.of(new PExpr.Ref(field.get().fieldName(), field.get().isString(),
                    subscripts));
        }
        return symbols.field(token)
                .map(f -> new PExpr.Ref(f.fieldName(), f.isString(), List.of()));
    }

    /** The condition of an IF statement, as a condition tree. */
    public PCond parseBranchCondition(CompoundStatement cs) {
        return conditions.parseBranchCondition(cs);
    }

    /** A condition written as text, such as the UNTIL phrase of a PERFORM, as a condition tree. */
    public PCond parseCondition(String text) {
        return conditions.parseCondition(text);
    }

    /** The condition of one WHEN arm of an EVALUATE on the given subject. */
    public PCond evaluateArm(String subject, String whenLabel) {
        return conditions.evaluateArm(subject, whenLabel);
    }
}
