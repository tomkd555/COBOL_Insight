package jp.cobolinsight.frontend.jcl;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jp.cobolinsight.frontend.jcl.RawJcl.RawItem;
import jp.cobolinsight.frontend.jcl.RawJcl.RawProc;
import jp.cobolinsight.frontend.jcl.gen.JCLParser;

/** The in-stream PROC being read, from its PROC statement to the PEND or JOB card that ends it. */
final class OpenProc {

    private final LineBook lines;
    private String name;
    private int line;
    private Map<String, String> defaults;
    private List<RawItem> items;

    OpenProc(LineBook lines) {
        this.lines = lines;
    }

    /** Opens the PROC a PROC statement names, with the defaults of its symbolic parameters. */
    void open(JCLParser.ProcStatementContext ctx) {
        name = ctx.procName() == null ? "" : ctx.procName().getText();
        line = lines.line(ctx);
        defaults = new LinkedHashMap<>();
        items = new ArrayList<>();
        for (JCLParser.DefinedSymbolicParametersContext group : ctx.definedSymbolicParameters()) {
            for (JCLParser.DefineSymbolicParameterContext parm : group.defineSymbolicParameter()) {
                if (parm.PROC_PARM_NAME() == null) {
                    lines.skip(parm);
                    continue;
                }
                defaults.put(parm.PROC_PARM_NAME().getText(),
                        parm.keywordOrSymbolic() == null ? "" : parm.keywordOrSymbolic().getText());
            }
        }
    }

    boolean isOpen() {
        return name != null;
    }

    /** The line of the PROC statement. */
    int line() {
        return line;
    }

    /** The items of the PROC body, or null when no PROC is open. */
    List<RawItem> items() {
        return items;
    }

    /** The PROC read so far, then nothing open; null when no PROC is open. */
    RawProc close(String sourceFile) {
        if (name == null) {
            return null;
        }
        RawProc proc = new RawProc(name, sourceFile, new LinkedHashMap<>(defaults),
                List.copyOf(items));
        name = null;
        defaults = null;
        items = null;
        return proc;
    }
}
