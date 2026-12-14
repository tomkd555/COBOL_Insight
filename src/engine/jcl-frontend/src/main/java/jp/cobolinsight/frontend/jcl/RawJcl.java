package jp.cobolinsight.frontend.jcl;

import java.util.List;
import java.util.Map;

/** The raw shape of a JCL source as the listener collects it, before any expansion. */
final class RawJcl {

    private RawJcl() {
    }

    /**
     * One DD statement, or one entry of a DD concatenation. {@code parameters} is every keyword of
     * the statement as written, symbols unresolved; {@code concatIndex} is 0 for the named DD and
     * 1 upwards for each nameless statement under it.
     */
    record RawDd(String ddName, Map<String, String> parameters, List<String> inStreamData,
            int concatIndex, int line) {
    }

    /** An item of a job or PROC body, in source order. */
    sealed interface RawItem {
        int line();
    }

    /**
     * An EXEC statement with the DD statements that follow it and the members INCLUDEd into it.
     * An INCLUDE written after an EXEC contributes its DD statements to that step, which is what
     * {@code includes} carries; an INCLUDE at job or PROC level is an item of its own.
     */
    record RawStep(String name, boolean execPgm, String target, String condition,
            Map<String, String> procArguments, Map<String, String> parameters,
            List<RawDd> ddStatements, List<String> includes, int line) implements RawItem {
    }

    /** An INCLUDE statement, expanded in place from the member library. */
    record RawInclude(String member, int line) implements RawItem {
    }

    /** A PROC definition, in-stream or catalogued, with the file it was read from. */
    record RawProc(String name, String sourceFile, Map<String, String> defaults,
            List<RawItem> items) {
    }

    /** One JOB card with the items that follow it. */
    record RawJob(String name, String condition, Map<String, String> parameters,
            List<RawDd> joblib, RawDd syschk,
            Map<String, Map<String, String>> outputStatements, List<String> jcllib,
            List<RawItem> items, int line) {
    }
}
