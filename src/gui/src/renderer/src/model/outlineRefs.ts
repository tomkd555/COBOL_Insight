import type { Candidate, OutlineNode, OutlineRef } from "./cobolOutlineTypes";

/**
 * The references of an outline, resolved once every definition is known, so a forward reference
 * counts; and the nodes by key, the first of a key winning.
 */
export function outlineRefs(
  nodes: readonly OutlineNode[],
  candidates: readonly Candidate[],
): { byKey: Map<string, OutlineNode>; refs: OutlineRef[] } {
  const byKey = new Map<string, OutlineNode>();
  const byName = new Map<string, OutlineNode[]>();
  for (const node of nodes) {
    if (!byKey.has(node.key)) {
      byKey.set(node.key, node);
    }
    if (node.procedure) {
      const named = byName.get(node.name);
      if (named === undefined) {
        byName.set(node.name, [node]);
      } else {
        named.push(node);
      }
    }
  }
  const refs: OutlineRef[] = [];
  for (const candidate of candidates) {
    const named = byName.get(candidate.name);
    if (named === undefined) {
      continue;
    }
    const target =
      (candidate.qualifier === null
        ? undefined
        : named.find((node) => node.section === candidate.qualifier)) ??
      named.find((node) => node.kind === "paragraph" && node.section === candidate.section) ??
      (named[0] as OutlineNode);
    refs.push({
      line: candidate.line,
      startColumn: candidate.start + 1,
      endColumn: candidate.start + candidate.name.length + 1,
      key: target.key,
    });
  }
  return { byKey, refs };
}
