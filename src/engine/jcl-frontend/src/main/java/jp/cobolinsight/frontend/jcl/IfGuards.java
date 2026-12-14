package jp.cobolinsight.frontend.jcl;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.Interval;

import jp.cobolinsight.frontend.jcl.gen.JCLParser;

import static jp.cobolinsight.frontend.jcl.ContextReads.recovered;
import static jp.cobolinsight.frontend.jcl.ContextReads.written;

/** The IF statements enclosing the current position, and the guard they put on a step. */
final class IfGuards {

    /** What an IF statement ends with, and what the ELSE branch of it ends with instead. */
    private static final String THEN = "THEN";
    private static final String ELSE = "ELSE";

    /** The guard an IF the parser could not read states: a test that stands there unread. */
    private static final String UNREADABLE_IF = "IF(?)" + THEN;

    /** The IF statements enclosing the current position, innermost first. */
    private final Deque<String> ifGuards = new ArrayDeque<>();

    void enter(JCLParser.IfStatementContext ctx) {
        if (!written(ctx.IF()) || recovered(ctx)) {
            // Its place on the stack is kept all the same, so the ELSE and the ENDIF that close it
            // still match this IF and not the one around it.
            unreadable();
            return;
        }
        ifGuards.push(ifText(ctx));
    }

    /**
     * The test an IF statement states, read from the IF keyword onwards. What stands before it is
     * the name field, which labels the statement and takes no part in the test.
     *
     * <p>The text comes from the characters the parser read rather than from the tokens it kept,
     * because a blank the author wrote is no token of the tree and JCL needs one to tell
     * {@code AND STEP020.RUN} from a step name of its own. A test written across a continuation is
     * run back together, the {@code //} the next line opens with standing for the blank it holds.
     */
    private static String ifText(JCLParser.IfStatementContext ctx) {
        Token start = ctx.IF().getSymbol();
        Token stop = ctx.getStop();
        if (start.getInputStream() == null || stop == null
                || stop.getStopIndex() < start.getStartIndex()) {
            return UNREADABLE_IF;
        }
        return start.getInputStream()
                .getText(Interval.of(start.getStartIndex(), stop.getStopIndex()))
                .replaceAll("\\s*\\R\\s*//\\s*", " ");
    }

    /** An IF statement the parser could not read, whose test the model states as unread. */
    void unreadable() {
        ifGuards.push(UNREADABLE_IF);
    }

    /** The ELSE branch of the innermost IF: the same test, holding when it does not. */
    void toElse() {
        if (ifGuards.isEmpty()) {
            return;
        }
        String guard = ifGuards.pop();
        ifGuards.push(guard.endsWith(THEN)
                ? guard.substring(0, guard.length() - THEN.length()) + ELSE : guard);
    }

    void close() {
        if (!ifGuards.isEmpty()) {
            ifGuards.pop();
        }
    }

    void clear() {
        ifGuards.clear();
    }

    /**
     * Everything that guards the step: its own COND and the IF statements enclosing it, every one
     * of them outermost first, joined by one blank. On z/OS both apply — the IF decides whether
     * the step is selected and the COND whether it is bypassed — so a step that codes both keeps
     * both. An IF the parser could not read stands in the text as {@code IF(?)THEN}, so a reader
     * sees that a guard is there and that nobody read it.
     *
     * <p>The step's own COND stands first, because that is where a reader looks for it and where
     * the rules that tell a COND from an enclosing IF read it.
     */
    String guarded(String condition) {
        if (ifGuards.isEmpty()) {
            return condition;
        }
        StringBuilder out = new StringBuilder(condition == null ? "" : condition);
        for (Iterator<String> nest = ifGuards.descendingIterator(); nest.hasNext();) {
            out.append(out.length() == 0 ? "" : " ").append(nest.next());
        }
        return out.toString();
    }
}
