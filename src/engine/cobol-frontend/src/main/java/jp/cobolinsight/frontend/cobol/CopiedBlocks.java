package jp.cobolinsight.frontend.cobol;

import org.eclipse.lsp.cobol.common.model.Locality;
import org.eclipse.lsp.cobol.common.model.tree.CopyNode;
import org.eclipse.lsp.cobol.common.model.tree.EvaluateNode;
import org.eclipse.lsp.cobol.common.model.tree.EvaluateWhenOtherNode;
import org.eclipse.lsp.cobol.common.model.tree.IfElseNode;
import org.eclipse.lsp.cobol.common.model.tree.IfNode;
import org.eclipse.lsp.cobol.common.model.tree.Node;
import org.eclipse.lsp.cobol.common.model.tree.ParagraphNode;
import org.eclipse.lsp.cobol.common.model.tree.ParagraphsNode;
import org.eclipse.lsp.cobol.common.model.tree.PerformNode;
import org.eclipse.lsp.cobol.common.model.tree.ProcedureDivisionBodyNode;
import org.eclipse.lsp.cobol.common.model.tree.ProcedureDivisionNode;
import org.eclipse.lsp.cobol.common.model.tree.ProcedureSectionNode;
import org.eclipse.lsp.cobol.common.model.tree.ProgramNode;
import org.eclipse.lsp.cobol.common.model.tree.SentenceNode;
import org.eclipse.lsp.cobol.common.model.tree.SubroutineNode;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static jp.cobolinsight.frontend.cobol.ExecBlocks.isExecBlock;

/** Places the EXEC blocks a COPY brings into the PROCEDURE DIVISION in the order the program writes them. */
final class CopiedBlocks {

    private final Map<Node, CopyNode> copyOfBlock;
    private final Map<CopyNode, List<Node>> blocksOfCopy;
    private final Map<Node, List<CopyNode>> copiesOwnedBy;
    private final SourceLocations locations;

    CopiedBlocks(Map<Node, CopyNode> copyOfBlock, Map<CopyNode, List<Node>> blocksOfCopy,
            Map<Node, List<CopyNode>> copiesOwnedBy, SourceLocations locations) {
        this.copyOfBlock = copyOfBlock;
        this.blocksOfCopy = blocksOfCopy;
        this.copiesOwnedBy = copiesOwnedBy;
        this.locations = locations;
    }

    /**
     * Pairs each EXEC block a COPY brings into the PROCEDURE DIVISION with that COPY statement.
     * Che4z's dialects add such a block to the tree after the parse, at the first place its
     * copybook position maps to: the last child of a sentence, under a CopyNode, a direct child of
     * the paragraph, or nested inside an earlier block from the same copybook line. The blocks of
     * every inclusion of one copybook gather at one such place, which may lie in another paragraph
     * or branch. Each inclusion still brings one block per copybook position, so the n-th block
     * at a copybook position belongs to the n-th COPY of that copybook in written order. A COPY
     * held by a node other than the statement containers this mapper orders, and a block left over
     * once each COPY of its copybook has one, stay where Che4z put them; so does a block inside a
     * paragraph a copybook declares.
     *
     * <p>A COPY written among a paragraph's sentences can hang off the PROCEDURE DIVISION or its
     * section in place of the paragraph, as the last COPY of the program does. A COPY Che4z hangs
     * at procedure level belongs to the procedure whose header comes last before it.
     */
    void assignCopiedBlocks(ProgramNode program) {
        List<Node> blocks = new ArrayList<>();
        List<CopyNode> copies = new ArrayList<>();
        List<Node> headers = new ArrayList<>();
        collectCopied(program, false, blocks, copies, headers);
        copies.sort(Comparator.comparingLong(CopiedBlocks::key));
        headers.sort(Comparator.comparingLong(CopiedBlocks::key));
        for (CopyNode copy : copies) {
            if (isProcedureLevel(copy.getParent())) {
                Node owner = null;
                for (Node header : headers) {
                    if (key(header) <= key(copy)) {
                        owner = header;
                    }
                }
                if (owner == null) {
                    owner = copy.getParent();
                    while (owner != null && !(owner instanceof ProcedureDivisionBodyNode)) {
                        owner = owner.getParent();
                    }
                }
                if (owner != null) {
                    copiesOwnedBy.computeIfAbsent(owner, k -> new ArrayList<>()).add(copy);
                }
            }
        }
        Map<String, List<CopyNode>> copiesOf = new HashMap<>();
        for (CopyNode copy : copies) {
            copiesOf.computeIfAbsent(locations.fileOf(copy.getUri()), k -> new ArrayList<>()).add(copy);
        }
        Map<String, List<Node>> atPosition = new LinkedHashMap<>();
        for (Node block : blocks) {
            atPosition.computeIfAbsent(locations.fileOf(block.getLocality().getUri()) + "\n" + key(block),
                    k -> new ArrayList<>()).add(block);
        }
        for (List<Node> same : atPosition.values()) {
            List<CopyNode> inclusions = copiesOf.getOrDefault(
                    locations.fileOf(same.get(0).getLocality().getUri()), List.of());
            for (int i = 0; i < Math.min(same.size(), inclusions.size()); i++) {
                copyOfBlock.put(same.get(i), inclusions.get(i));
                blocksOfCopy.computeIfAbsent(inclusions.get(i), k -> new ArrayList<>())
                        .add(same.get(i));
            }
        }
        blocksOfCopy.values().forEach(list -> list.sort(Comparator.comparingLong(
                CopiedBlocks::key)));
    }

    /**
     * The copied EXEC blocks, the program's COPY statements and the procedure headers the program
     * file writes, of the PROCEDURE DIVISION under {@code node}. Nested programs, the arguments of
     * a CALL and the paragraphs and sections a copybook declares are left out.
     */
    private void collectCopied(Node node, boolean inProcedure, List<Node> blocks,
            List<CopyNode> copies, List<Node> headers) {
        for (Node child : node.getChildren()) {
            if (child instanceof ProgramNode || child instanceof SubroutineNode) {
                continue;
            }
            boolean in = inProcedure || child instanceof ProcedureDivisionNode;
            if (child instanceof ParagraphNode || child instanceof ProcedureSectionNode) {
                if (!locations.inProgramFile(child.getLocality())) {
                    continue;
                }
                headers.add(child);
            }
            if (in && child instanceof CopyNode copy && copy.getUri() != null
                    && locations.inProgramFile(copy.getLocality())
                    && (isContainer(copy.getParent()) || isProcedureLevel(copy.getParent()))) {
                copies.add(copy);
            } else if (in && isExecBlock(child) && child.getLocality() != null
                    && child.getLocality().getRange() != null
                    && !locations.inProgramFile(child.getLocality())) {
                blocks.add(child);
            }
            collectCopied(child, in, blocks, copies, headers);
        }
    }

    /** Whether the children of {@code node} below procedure level go through {@link #inWrittenOrder}. */
    private static boolean isContainer(Node node) {
        return node instanceof SentenceNode
                || node instanceof IfNode || node instanceof IfElseNode
                || node instanceof EvaluateNode || node instanceof EvaluateWhenOtherNode
                || node instanceof PerformNode perform && perform.isInline();
    }

    /** Whether a COPY hung off {@code node} stands among some procedure's sentences. */
    private static boolean isProcedureLevel(Node node) {
        return node instanceof ParagraphNode || node instanceof ProcedureSectionNode
                || node instanceof ProcedureDivisionBodyNode || node instanceof ParagraphsNode;
    }

    List<Node> inWrittenOrder(Node container) {
        return inWrittenOrder(container.getChildren());
    }

    /**
     * {@code children} in the order the program writes them. A node of the program file stands
     * at its own position. The EXEC blocks paired with a COPY stand at that COPY statement in
     * copybook order, and the CopyNode itself drops out; a block paired with a COPY elsewhere
     * drops out here. A statement Che4z expanded from a copybook in line stands at the first COPY
     * here that names its copybook, comes after the program-file node before it and has blocks
     * placed at it, at its copybook position: it keeps its order among that COPY's blocks. Any
     * other node keeps its place after the node Che4z put before it, and an unpaired block Che4z
     * nested inside a block follows that block.
     */
    List<Node> inWrittenOrder(List<Node> children) {
        List<Node> nodes = new ArrayList<>();
        List<long[]> keys = new ArrayList<>();
        List<CopyNode> copiesHere = children.stream().filter(CopyNode.class::isInstance)
                .map(CopyNode.class::cast).filter(blocksOfCopy::containsKey).toList();
        long[] last = {-1, 0};
        long[] previous = last;
        for (Node child : children) {
            if (child instanceof CopyNode copy) {
                for (Node block : blocksOfCopy.getOrDefault(copy, List.of())) {
                    long[] at = {key(copy), key(block)};
                    for (Node node : withUnpairedNested(block)) {
                        nodes.add(node);
                        keys.add(at);
                    }
                }
                continue;
            }
            if (copyOfBlock.containsKey(child)) {
                continue;
            }
            long[] at = previous;
            if (locations.inProgramFile(child.getLocality())) {
                last = new long[] {key(child), 0};
                at = last;
            } else if (!isExecBlock(child) && child.getLocality() != null) {
                String copybook = locations.fileOf(child.getLocality().getUri());
                long after = last[0];
                at = copiesHere.stream()
                        .filter(copy -> locations.fileOf(copy.getUri()).equals(copybook) && key(copy) > after)
                        .mapToLong(CopiedBlocks::key).min()
                        .stream().mapToObj(copy -> new long[] {copy, key(child)})
                        .findFirst().orElse(previous);
            }
            previous = at;
            for (Node node : isExecBlock(child) ? withUnpairedNested(child) : List.of(child)) {
                nodes.add(node);
                keys.add(at);
            }
        }
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < nodes.size(); i++) {
            order.add(i);
        }
        order.sort(Comparator.<Integer>comparingLong(i -> keys.get(i)[0])
                .thenComparingLong(i -> keys.get(i)[1]));
        return order.stream().map(nodes::get).toList();
    }

    /** {@code block} followed by the EXEC blocks nested inside it that no COPY was paired with. */
    private List<Node> withUnpairedNested(Node block) {
        List<Node> out = new ArrayList<>(List.of(block));
        block.getDepthFirstStream().skip(1).filter(ExecBlocks::isExecBlock)
                .filter(nested -> !copyOfBlock.containsKey(nested)).forEach(out::add);
        return out;
    }

    /** A node's start as one number that orders positions within one file. */
    static long key(Node node) {
        Locality locality = node.getLocality();
        if (locality == null || locality.getRange() == null) {
            return -1;
        }
        org.eclipse.lsp4j.Position start = locality.getRange().getStart();
        return start.getLine() * 1_000_000L + start.getCharacter();
    }
}
