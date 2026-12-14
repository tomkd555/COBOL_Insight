package jp.cobolinsight.rules.cfg;

import jp.cobolinsight.core.semantic.CobolSemanticModel;
import jp.cobolinsight.core.semantic.EmbeddedBlock;
import jp.cobolinsight.core.semantic.EmbeddedBlockKind;
import jp.cobolinsight.core.sql.WheneverClause;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** The WHENEVER statements of a program, and whether one is in effect for an SQL statement. */
final class SqlWhenevers {

    private SqlWhenevers() {
    }

    /**
     * One WHENEVER statement: its program line, its place among the model's blocks, its condition
     * and whether it branches (GO TO or PERFORM) where a CONTINUE leaves the flow alone.
     */
    record Whenever(int line, int order, String condition, boolean branches) {
    }

    /** Every WHENEVER of the program in source order. */
    static List<Whenever> whenevers(CobolSemanticModel model,
            Map<EmbeddedBlock, Integer> programLines) {
        List<Whenever> whenevers = new ArrayList<>();
        List<EmbeddedBlock> blocks = model.embeddedBlocks();
        for (int order = 0; order < blocks.size(); order++) {
            EmbeddedBlock block = blocks.get(order);
            int index = order;
            if (block.kind() == EmbeddedBlockKind.SQL) {
                WheneverClause.clauseOf(block.text()).ifPresent(clause -> whenevers.add(
                        new Whenever(programLines.get(block), index, clause.condition(),
                                clause.branches())));
            }
        }
        whenevers.sort(Comparator.comparingInt(Whenever::line)
                .thenComparingInt(Whenever::order));
        return whenevers;
    }

    /**
     * Whether a branching WHENEVER for the condition is in effect at the program line, ahead of
     * the block at {@code order} among the model's blocks when both stand on that line. The
     * precompiler applies WHENEVER in source order, so the last one before the line decides, and
     * a CONTINUE there cancels an earlier GO TO or PERFORM.
     */
    static boolean inEffect(List<Whenever> whenevers, String condition, int line,
            int order) {
        boolean branches = false;
        for (Whenever whenever : whenevers) {
            boolean before = whenever.line() < line
                    || (whenever.line() == line && whenever.order() < order);
            if (before && whenever.condition().equals(condition)) {
                branches = whenever.branches();
            }
        }
        return branches;
    }
}
