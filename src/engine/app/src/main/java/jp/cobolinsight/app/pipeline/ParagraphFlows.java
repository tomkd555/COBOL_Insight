package jp.cobolinsight.app.pipeline;

import jp.cobolinsight.analysis.dataflow.CfgBuilder;
import jp.cobolinsight.core.semantic.CallRelation;
import jp.cobolinsight.core.semantic.EmbeddedBlock;
import jp.cobolinsight.core.semantic.EmbeddedBlockKind;
import jp.cobolinsight.core.semantic.GoToStatement;
import jp.cobolinsight.core.semantic.NestedBranches;
import jp.cobolinsight.core.semantic.PerformRelation;
import jp.cobolinsight.core.semantic.Procedure;
import jp.cobolinsight.core.semantic.ProcedureMap;
import jp.cobolinsight.core.semantic.ProgramLines;
import jp.cobolinsight.core.semantic.SimpleStatement;
import jp.cobolinsight.core.semantic.Statement;
import jp.cobolinsight.core.semantic.Statements;
import jp.cobolinsight.core.source.SourcePosition;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** The flows out of a paragraph that PARAGRAPH_EDGE records, collected from its statements. */
final class ParagraphFlows {

    private ParagraphFlows() {
    }

    /**
     * One flow out of a paragraph. {@code thruName} is the THRU end of a PERFORM, null otherwise;
     * the two sections are the qualifiers the names are written with. {@code line} is the line of
     * the program's own file the row carries.
     */
    record ParagraphFlow(String kind, String toName, Optional<String> toSection,
            String thruName, Optional<String> thruSection, int line) {

        static ParagraphFlow to(String kind, String toName, Optional<String> toSection,
                int line) {
            return new ParagraphFlow(kind, toName, toSection, null, Optional.empty(), line);
        }
    }

    /**
     * A flow of one statement and where the words that make it stand in the statement's file,
     * which is what orders the flows of one statement.
     */
    private record PlacedFlow(ParagraphFlow flow, int line, int column) {
    }

    /** The PARAGRAPH id of the procedure at {@code index}, null for a name that matched none. */
    static Long paragraphIdAt(List<Long> paragraphIds, int index) {
        return index < 0 ? null : paragraphIds.get(index);
    }

    /**
     * Whether the end of a paragraph falls into the next one: whether its statements can
     * complete normally, by the rule the control flow graph's chains follow
     * ({@link CfgBuilder#canCompleteNormally}).
     */
    static boolean fallsThrough(Procedure procedure) {
        return CfgBuilder.canCompleteNormally(procedure.statements());
    }

    /**
     * Collects the flows of the statements in source order, including those nested inside IF,
     * EVALUATE and the like. Each PERFORM relation yields a single edge, from the statement
     * {@code procedureMap} gives it to.
     */
    static void collectFlows(List<Statement> statements, ProcedureMap procedureMap,
            ProgramLines lines, List<ParagraphFlow> flows) {
        Statements.walk(statements, statement -> {
            if (statement instanceof GoToStatement goTo) {
                Integer copyLine = lines.copyLineOf(goTo);
                int line = copyLine != null ? copyLine : goTo.range().start().line();
                for (int t = 0; t < goTo.targets().size(); t++) {
                    flows.add(ParagraphFlow.to("GOTO", goTo.targets().get(t),
                            goTo.targetSections().get(t), line));
                }
            } else if (statement instanceof SimpleStatement simple) {
                collectSimpleFlows(simple, procedureMap, lines, flows);
            }
        });
    }

    /**
     * The flows of one simple statement, in the order their words stand in it. The PERFORM
     * relations, CALL relations and EXEC CICS LINK/XCTL blocks {@code procedureMap} gives the
     * statement cover the statement itself and what a phrase of it writes, such as
     * {@code AT END PERFORM x}, {@code ON EXCEPTION PERFORM x} or
     * {@code AT END EXEC CICS LINK ... END-EXEC}, and the INPUT and OUTPUT PROCEDURE of a SORT or
     * MERGE. A GO TO written in a phrase is a GOTO row, one for every target of its DEPENDING ON
     * form.
     *
     * <p>The GOTO rows hold transfers of control taken where they are written, and nothing else:
     * the PROCEED TO target of an ALTER changes another paragraph's GO TO, the label of an
     * EXEC CICS HANDLE is jumped to later by CICS, and the {@code GO TO} of an
     * {@code EXEC SQL WHENEVER} is taken after a later statement. Those stay edges of the
     * control flow graph, where reachability needs them, and give no row here.
     *
     * <p>Every row carries the line it is written on. A statement a COPY member brings in
     * carries the line of the COPY statement in the program for every row.
     */
    private static void collectSimpleFlows(SimpleStatement simple, ProcedureMap procedureMap,
            ProgramLines lines, List<ParagraphFlow> flows) {
        List<PlacedFlow> placed = new ArrayList<>();
        for (PerformRelation perform : procedureMap.performsOf(simple)) {
            SourcePosition at = perform.range().start();
            placed.add(new PlacedFlow(new ParagraphFlow("PERFORM", perform.targetProcedure(),
                    perform.targetSection(), perform.thruProcedure().orElse(null),
                    perform.thruSection(), at.line()), at.line(), at.column()));
        }
        for (CallRelation call : procedureMap.callsOf(simple)) {
            SourcePosition at = call.range().start();
            placed.add(new PlacedFlow(ParagraphFlow.to("CALL", call.target(), Optional.empty(),
                    at.line()), at.line(), at.column()));
        }
        for (EmbeddedBlock block : procedureMap.blocksOf(simple)) {
            String program = block.operands().get("PROGRAM");
            String kind = block.kind() == EmbeddedBlockKind.CICS_LINK ? "CALL"
                    : block.kind() == EmbeddedBlockKind.CICS_XCTL ? "XCTL" : null;
            if (kind != null && program != null && !program.isBlank()) {
                SourcePosition at = block.range().start();
                placed.add(new PlacedFlow(ParagraphFlow.to(kind, program, Optional.empty(),
                        at.line()), at.line(), at.column()));
            }
        }
        if (!"EXEC SQL".equals(simple.verb())) {
            for (NestedBranches.Branch branch : NestedBranches.goToBranches(simple.text())) {
                SourcePosition at = positionOf(simple, branch);
                placed.add(new PlacedFlow(ParagraphFlow.to("GOTO", branch.target(),
                        branch.section(), at.line()), at.line(), at.column()));
            }
        }
        // One statement's words lie in one file, so among them line and column give the order.
        placed.sort(Comparator.comparingInt(PlacedFlow::line).thenComparingInt(PlacedFlow::column));
        Integer copyLine = lines.copyLineOf(simple);
        for (PlacedFlow flow : placed) {
            flows.add(copyLine == null ? flow.flow() : new ParagraphFlow(flow.flow().kind(),
                    flow.flow().toName(), flow.flow().toSection(), flow.flow().thruName(),
                    flow.flow().thruSection(), copyLine));
        }
    }

    /**
     * Where a branch read off a statement's text stands. The text starts at the statement's own
     * column on its first line and at column 1 on every later one.
     */
    private static SourcePosition positionOf(SimpleStatement simple, NestedBranches.Branch branch) {
        SourcePosition start = simple.range().start();
        int column = branch.line() == 0 ? start.column() + branch.offset() : branch.offset() + 1;
        return new SourcePosition(start.file(), start.line() + branch.line(), column,
                SourcePosition.UNKNOWN_BYTE_OFFSET);
    }
}
