/** The outline of a COBOL text: its nodes, folding ranges and references, and the scanner's working records. */

export type OutlineKind = "division" | "section" | "paragraph" | "declaratives";

export interface OutlineNode {
  /** What identifies the node across edits: its name, with the section's in front for a paragraph. */
  readonly key: string;
  readonly kind: OutlineKind;
  readonly name: string;
  /** The section a paragraph belongs to, or null. */
  readonly section: string | null;
  /** How deep the node sits in the outline, 0 for a division. */
  readonly depth: number;
  /** One-based, both ends included. */
  readonly startLine: number;
  readonly endLine: number;
  /** Whether a PERFORM or GO TO can name it: a section or paragraph of the procedure division. */
  readonly procedure: boolean;
}

/** A range that folds, in one-based lines. The first line stays in view. */
export interface FoldRange {
  readonly start: number;
  readonly end: number;
  readonly comment: boolean;
}

/**
 * One place the text names a section or paragraph, in Monaco's one-based columns. `endColumn` is the
 * column just past the name, and it counts as part of the reference (resolveAt): a press with the
 * caret right after the name still names it.
 */
export interface OutlineRef {
  readonly line: number;
  readonly startColumn: number;
  readonly endColumn: number;
  /** The key of the node it names. */
  readonly key: string;
}

export interface CobolOutline {
  /** In source order. */
  readonly nodes: readonly OutlineNode[];
  readonly folds: readonly FoldRange[];
  readonly refs: readonly OutlineRef[];
  readonly byKey: ReadonlyMap<string, OutlineNode>;
  /** The key of where execution starts, or null when the text holds no procedure. */
  readonly defaultRoot: string | null;
}

/** Character offsets of the indicator, area A, area B and the identification area; -1 when out of reach. */
export type AreaOffsets = readonly [number, number, number, number];

export interface OpenNode {
  key: string;
  kind: OutlineKind;
  name: string;
  section: string | null;
  depth: number;
  startLine: number;
  endLine: number;
  procedure: boolean;
}

export interface Candidate {
  readonly line: number;
  readonly start: number;
  readonly name: string;
  readonly section: string | null;
  qualifier: string | null;
}

export interface Block {
  readonly verb: string;
  readonly line: number;
}
