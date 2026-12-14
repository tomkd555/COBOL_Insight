package jp.cobolinsight.transpile.proc;

import jp.cobolinsight.core.semantic.EmbeddedBlock;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static jp.cobolinsight.transpile.proc.OperandTokens.splitTokens;

/** The stub text an EXEC CICS or EXEC SQL block becomes: its command and the operand suffix. */
final class EmbeddedStubs {

    private EmbeddedStubs() {
    }

    static String cicsCommand(EmbeddedBlock block) {
        return switch (block.kind()) {
            case CICS_SEND_MAP -> "SEND MAP";
            case CICS_RECEIVE_MAP -> "RECEIVE MAP";
            case CICS_XCTL -> "XCTL";
            case CICS_LINK -> "LINK";
            case CICS_START -> "START";
            case CICS_RETURN_TRANSID, CICS_RETURN -> "RETURN";
            case CICS_HANDLE_CONDITION -> "HANDLE CONDITION";
            case CICS_OTHER -> otherCicsCommand(block.text());
            case SQL -> "";
        };
    }

    /** The first word after EXEC CICS, in uppercase: READ, WRITEQ, ASSIGN, ... */
    private static String otherCicsCommand(String text) {
        List<String> toks = splitTokens(text.trim());
        int i = 0;
        if (i < toks.size() && toks.get(i).equalsIgnoreCase("EXEC")) {
            i++;
        }
        if (i < toks.size() && toks.get(i).equalsIgnoreCase("CICS")) {
            i++;
        }
        return i < toks.size() ? toks.get(i).toUpperCase(Locale.ROOT) : "";
    }

    /** Returns the leading verb of an EXEC SQL body in uppercase (DECLARE ... CURSOR becomes "DECLARE CURSOR"). */
    static String sqlCommand(String text) {
        List<String> toks = splitTokens(text.trim());
        int i = 0;
        if (i < toks.size() && toks.get(i).equalsIgnoreCase("EXEC")) {
            i++;
        }
        if (i < toks.size() && toks.get(i).equalsIgnoreCase("SQL")) {
            i++;
        }
        if (i >= toks.size()) {
            return "";
        }
        String verb = toks.get(i).toUpperCase(Locale.ROOT);
        if (verb.equals("DECLARE")) {
            for (String t : toks) {
                if (t.equalsIgnoreCase("CURSOR")) {
                    return "DECLARE CURSOR";
                }
            }
        }
        return verb;
    }

    static String operandSuffix(Map<String, String> operands) {
        if (operands.isEmpty()) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, String> entry : operands.entrySet()) {
            parts.add(entry.getKey() + "=" + entry.getValue());
        }
        return " (" + String.join(", ", parts) + ")";
    }
}
