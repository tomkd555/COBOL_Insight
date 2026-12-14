package jp.cobolinsight.frontend.jcl;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import org.antlr.v4.runtime.ParserRuleContext;

import jp.cobolinsight.frontend.jcl.JclSegmentedParse.Salvaged;

/** The lines of one source the listener has read: which the model holds, which it skipped. */
final class LineBook {

    /** Lines whose statement could not be read whole, in the order they were met. */
    private final List<Integer> skippedLines = new ArrayList<>();
    /** Parameters the grammar answered with an errorChars node, which are kept as written. */
    private final List<Salvaged> salvagedParameters = new ArrayList<>();
    /** Lines the model has a row for, which is what an unread statement is measured against. */
    private final Set<Integer> modelledLines = new LinkedHashSet<>();

    private int lineOffset;

    /** What to add to every line the parser reports, so a statement read alone keeps its place. */
    void lineOffset(int offset) {
        this.lineOffset = offset;
    }

    List<Integer> skippedLines() {
        return skippedLines;
    }

    /** The parameters this walk kept whole because nothing read them apart. */
    List<Salvaged> salvagedParameters() {
        return salvagedParameters;
    }

    Set<Integer> modelledLines() {
        return modelledLines;
    }

    /** Where a parameter the grammar could not read apart is reported, by the line it stands on. */
    Consumer<String> salvagedAt(int line) {
        return keyword -> salvagedParameters.add(new Salvaged(line, keyword, false));
    }

    int line(ParserRuleContext ctx) {
        return Math.max(1, (ctx.getStart() == null ? 1 : ctx.getStart().getLine()) + lineOffset);
    }

    void modelled(ParserRuleContext ctx) {
        modelledLines.add(line(ctx));
    }

    void skip(ParserRuleContext ctx) {
        skippedLines.add(line(ctx));
    }
}
