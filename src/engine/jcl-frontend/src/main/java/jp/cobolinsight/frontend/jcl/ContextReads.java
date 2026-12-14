package jp.cobolinsight.frontend.jcl;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNode;

import jp.cobolinsight.frontend.jcl.gen.JCLParser;

/** Whether a context the parser handed over can be read as written. */
final class ContextReads {

    private ContextReads() {
    }

    /**
     * Whether a COND parameter is the step's own. A {@code COND.procstep=} names a step inside the
     * PROC the EXEC calls, and belongs to that step rather than to the call; the expansion carries
     * it there.
     */
    static boolean unqualifiedCond(JCLParser.ExecParmCONDContext cond) {
        return cond != null && cond.EXEC_COND() != null
                && cond.EXEC_COND().getText().indexOf('.') < 0;
    }

    /**
     * Whether recovery had a hand in the tree. Both parse paths already discard a tree on the
     * first syntax error, so today this never changes the outcome; it is the belt to that pair of
     * braces, and what it guards against — a value made half of what was written and half of what
     * the parser invented — is what the fragment-error path exists to prevent.
     */
    static boolean recovered(ParseTree tree) {
        if (tree instanceof ErrorNode) {
            return true;
        }
        if (tree instanceof ParserRuleContext ctx && ctx.exception != null) {
            return true;
        }
        for (int i = 0; i < tree.getChildCount(); i++) {
            if (recovered(tree.getChild(i))) {
                return true;
            }
        }
        return false;
    }

    /** Whether a token stands in the source, as opposed to one recovery inserted to go on. */
    static boolean written(TerminalNode token) {
        return token != null && !(token instanceof ErrorNode);
    }
}
