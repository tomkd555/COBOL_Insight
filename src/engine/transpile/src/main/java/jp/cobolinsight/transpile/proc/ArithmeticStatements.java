package jp.cobolinsight.transpile.proc;

import jp.cobolinsight.core.source.SourceRange;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static jp.cobolinsight.transpile.proc.OperandTokens.count;
import static jp.cobolinsight.transpile.proc.OperandTokens.indexOfKeyword;
import static jp.cobolinsight.transpile.proc.OperandTokens.joinWithOp;
import static jp.cobolinsight.transpile.proc.OperandTokens.splitTokens;
import static jp.cobolinsight.transpile.proc.OperandTokens.stripFirstWord;
import static jp.cobolinsight.transpile.proc.OperandTokens.untranslated;

/** Parses the arithmetic statements ADD, SUBTRACT, MULTIPLY, DIVIDE and COMPUTE into assignments. */
final class ArithmeticStatements {

    private final OperandParser operands;

    ArithmeticStatements(OperandParser operands) {
        this.operands = operands;
    }

    List<ProcStmt> parseAdd(String text, SourceRange range) {
        List<String> toks = splitTokens(stripFirstWord(text));
        int givingIdx = indexOfKeyword(toks, "GIVING");
        int toIdx = indexOfKeyword(toks, "TO");
        if (toIdx >= 0 && givingIdx < 0) {
            List<PExpr> sources = parseOperands(toks.subList(0, toIdx));
            List<String> targetToks = toks.subList(toIdx + 1, toks.size());
            if (sources == null || targetToks.isEmpty()) {
                return untranslated(text, range, "ADD の被演算子が未解決");
            }
            List<ProcStmt> result = new ArrayList<>();
            for (String tt : targetToks) {
                Optional<PExpr> target = operands.parseOperand(tt);
                if (target.isEmpty() || !(target.get() instanceof PExpr.Ref ref)) {
                    return untranslated(text, range, "ADD 受信項目が未解決");
                }
                List<PExpr> parts = new ArrayList<>();
                parts.add(ref);
                for (PExpr source : sources) {
                    parts.add(new PExpr.Op("+"));
                    parts.add(source);
                }
                result.add(new ProcStmt.Assign(ref, new PExpr.Arith(parts), range, ""));
            }
            return result;
        }
        if (givingIdx >= 0) {
            List<PExpr> sources = parseOperands(toks.subList(0, givingIdx));
            List<String> targetToks = toks.subList(givingIdx + 1, toks.size());
            if (sources == null || sources.isEmpty() || targetToks.isEmpty()) {
                return untranslated(text, range, "ADD GIVING の被演算子が未解決");
            }
            PExpr sum = joinWithOp(sources, "+");
            List<ProcStmt> result = new ArrayList<>();
            for (String tt : targetToks) {
                Optional<PExpr> target = operands.parseOperand(tt);
                if (target.isEmpty() || !(target.get() instanceof PExpr.Ref ref)) {
                    return untranslated(text, range, "ADD GIVING 受信項目が未解決");
                }
                result.add(new ProcStmt.Assign(ref, sum, range, ""));
            }
            return result;
        }
        return untranslated(text, range, "ADD の構文を解釈できない");
    }

    List<ProcStmt> parseCompute(String text, SourceRange range) {
        List<String> toks = splitTokens(stripFirstWord(text));
        int eqIdx = indexOfKeyword(toks, "=");
        if (eqIdx < 1 || eqIdx + 1 >= toks.size()) {
            return untranslated(text, range, "COMPUTE の構文を解釈できない");
        }
        Optional<PExpr> arith = parseArithmetic(String.join(" ", toks.subList(eqIdx + 1, toks.size())));
        if (arith.isEmpty()) {
            return untranslated(text, range, "COMPUTE の式に未解決の項目がある");
        }
        // ROUNDED instructs rounding to the receiving item's digit count. Since the translated
        // assignment does not perform rounding, a note records that the specification was dropped.
        // ROUNDED is written after the receiving item, so the note is decided first.
        String note = toks.subList(0, eqIdx).stream().anyMatch(t -> t.equalsIgnoreCase("ROUNDED"))
                ? "ROUNDED の丸めは対訳へ反映しない" : "";
        List<ProcStmt> result = new ArrayList<>();
        for (int i = 0; i < eqIdx; i++) {
            if (toks.get(i).equalsIgnoreCase("ROUNDED")) {
                continue;
            }
            Optional<PExpr> target = operands.parseOperand(toks.get(i));
            if (target.isEmpty() || !(target.get() instanceof PExpr.Ref ref)) {
                return untranslated(text, range, "COMPUTE 受信項目が未解決");
            }
            result.add(new ProcStmt.Assign(ref, arith.get(), range, note));
        }
        return result.isEmpty() ? untranslated(text, range, "COMPUTE 受信項目が無い") : result;
    }

    private List<PExpr> parseOperands(List<String> tokens) {
        List<PExpr> result = new ArrayList<>();
        for (String token : tokens) {
            Optional<PExpr> operand = operands.parseOperand(token);
            if (operand.isEmpty()) {
                return null;
            }
            result.add(operand.get());
        }
        return result;
    }

    private Optional<PExpr> parseArithmetic(String text) {
        List<PExpr> parts = new ArrayList<>();
        for (String raw : text.trim().split("\\s+")) {
            if (raw.isEmpty()) {
                continue;
            }
            String rest = raw;
            List<PExpr> trailing = new ArrayList<>();
            while (rest.startsWith("(")) {
                parts.add(new PExpr.Op("("));
                rest = rest.substring(1);
            }
            // A trailing ')' is peeled off as an expression closing paren only for the portion that
            // is unmatched within the token, so as not to mistakenly strip a subscript paren
            // (the ')' in A(1)).
            while (rest.endsWith(")") && count(rest, ')') > count(rest, '(')) {
                trailing.add(new PExpr.Op(")"));
                rest = rest.substring(0, rest.length() - 1);
            }
            if (!rest.isEmpty()) {
                if (rest.equals("+") || rest.equals("-") || rest.equals("*") || rest.equals("/")) {
                    parts.add(new PExpr.Op(rest));
                } else {
                    Optional<PExpr> operand = operands.parseOperand(rest);
                    if (operand.isEmpty()) {
                        return Optional.empty();
                    }
                    parts.add(operand.get());
                }
            }
            parts.addAll(trailing);
        }
        return parts.isEmpty() ? Optional.empty() : Optional.of(new PExpr.Arith(parts));
    }
}
