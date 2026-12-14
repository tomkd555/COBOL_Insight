/**
 * Reading source text out of a copy of a terminal emulator screen.
 *
 * Where a file cannot be transferred off the host, the screen itself is copied: an ISPF edit, view
 * or browse panel, or an SEU display. The copy carries what the panel draws around the source — the
 * title and command rows, the line-number field to the left of every line, the scale and marker
 * rows, the key legend — and, where one screen after another was pasted, the lines two screens
 * share. This module takes those away and puts each line back at the column the panel says it
 * starts at.
 *
 * A panel is recognised by its title row, and an SEU display also by the shape of its numbered
 * rows. Other text with no title row is left to the caller's column range unless a kind is forced:
 * a numbered COBOL source pasted as it stands looks exactly like the rows of an edit panel, and
 * guessing would shift it by a column.
 */

import { expandTabs, splitLines } from "./importModel";
import type {
  ScreenKind,
  ScreenPaste,
  PanelKind,
  Segment,
  Screen,
  Line,
  Merged,
  Tally,
} from "./screenTypes";
import { UNBOUNDED, SHAPE_SHARE, EDIT_NUMBER, SEU_NUMBER } from "./screenPatterns";
import {
  titleOf,
  dropPanelHead,
  fieldStart,
  flagOf,
  editOrSeuRows,
  browseScreens,
} from "./screenRows";
import { mergeScreen, missingLines } from "./screenMerge";
import { regularIncrement, numberRows, risingRuns } from "./screenNumbers";

export type { PanelKind, ScreenKind, ScreenPaste } from "./screenTypes";

const PLAIN: ScreenPaste = {
  kind: "plain",
  lines: [],
  firstColumn: 1,
  removed: { chrome: 0, duplicates: 0 },
  conflicts: 0,
  unnumbered: 0,
  hidden: 0,
  kinds: [],
};

/**
 * Reads the source out of pasted screen text. `forced` names the panel for text that carries no
 * title row, such as a rectangle copied out of the middle of a screen.
 */
export function normalizeScreenPaste(text: string, forced?: PanelKind): ScreenPaste {
  const tally: Tally = { chrome: 0, unnumbered: 0 };
  const all = splitLines(text).map(expandTabs);
  const { head, titled } = titledSegments(all, tally);

  const filled = all.filter((row) => row.trim() !== "");
  const seuShaped =
    filled.length > 0 &&
    filled.filter((row) => /^ ?\d{4}\.\d{2}(?: |$)/.test(row)).length / filled.length >= SHAPE_SHARE;
  const titledKind = titled.length > 0 ? titled[0].kind : undefined;
  const kind: ScreenKind = forced ?? titledKind ?? (seuShaped ? "seu" : "plain");
  if (kind === "plain") {
    return PLAIN;
  }

  const segments = withGeometry(kind, head, titled);
  const { screens, firstColumn } = screensOf(segments, all, tally);

  const { blocks, merged, hidden } = mergedBlocks(screens);

  const texts = [...blocks.values()].flat().map((row) => row.text);
  while (texts.length > 0 && texts[texts.length - 1] === "") {
    texts.pop();
  }
  return {
    kind,
    lines: texts,
    firstColumn: firstColumn ?? 1,
    removed: { chrome: tally.chrome, duplicates: merged.duplicates },
    conflicts: merged.conflicts,
    unnumbered: tally.unnumbered,
    hidden,
    // A Map keeps its keys in the order they were first set, which is the order the kinds appear.
    kinds: [...blocks.keys()],
  };
}

/** The rows ahead of the first title row, and one segment for each title row with the rows under it. */
function titledSegments(all: readonly string[], tally: Tally): { head: string[]; titled: Segment[] } {
  const head: string[] = [];
  const titled: Segment[] = [];
  for (const [index, row] of all.entries()) {
    // The rows around a title row decide whether it is one, so it is asked with the whole text.
    const title = titleOf(all, index);
    if (title !== null) {
      dropPanelHead(titled.length === 0 ? head : (titled[titled.length - 1] as Segment).rows, tally);
      titled.push({ ...title, rows: [] });
      tally.chrome += 1;
    } else if (titled.length === 0) {
      head.push(row);
    } else {
      (titled[titled.length - 1] as Segment).rows.push(row);
    }
  }
  return { head, titled };
}

/** Every segment of the copy, each with the columns its screen shows. */
function withGeometry(kind: PanelKind, head: string[], titled: readonly Segment[]): Segment[] {
  // What precedes the first title row is a screen copied without it, and a title row can hold a
  // message where the window's extent stands. Such a screen takes the geometry of the first titled
  // screen of its kind, or, where there is none, what the text itself shows.
  return [
    {
      kind,
      titled: false,
      first: 1,
      width: UNBOUNDED,
      topLine: null,
      // Above a title row a blank row is the emulator's, where in forced text it is a source line.
      rows: titled.length === 0 ? head : head.filter((row) => row.trim() !== ""),
    },
    ...titled,
  ].map((segment) => {
    const model = titled.find((other) => other.kind === segment.kind && other.titled);
    return segment.titled || model === undefined
      ? segment
      : { ...segment, titled: true, first: model.first, width: model.width };
  });

}

/** The screens of every segment, and the record column the first numbered rows start at. */
function screensOf(
  segments: readonly Segment[],
  all: readonly string[],
  tally: Tally,
): { screens: Screen[]; firstColumn: number | null } {
  const editStart = fieldStart(all, (field) => EDIT_NUMBER.test(field), 6) ?? 0;
  const seuStart = fieldStart(all, (field) => SEU_NUMBER.test(field), 7) ?? 0;
  const screens: Screen[] = [];
  let firstColumn: number | null = null;
  for (const [index, segment] of segments.entries()) {
    let first = segment.first;
    const before = screens.length;
    if (segment.kind === "ispf-browse") {
      for (const items of browseScreens(segment, tally)) {
        screens.push({ kind: segment.kind, items, fill: false });
      }
    } else {
      const seu = segment.kind === "seu";
      const number = seu ? SEU_NUMBER : EDIT_NUMBER;
      const width = seu ? 7 : 6;
      const read = editOrSeuRows(
        segment,
        // Each screen says for itself where its number field starts: one can be copied with the
        // cell ahead of the field and the next without it. A screen with no numbered row goes by
        // where its rows read as flags, labels or commands, and failing that by the rest of the text.
        fieldStart(segment.rows, (field) => number.test(field), width) ??
          fieldStart(segment.rows, (field) => flagOf(segment.kind, field) !== null, width) ??
          (seu ? seuStart : editStart),
        tally,
        // Only the text ahead of the first title row was copied without one.
        index === 0,
      );
      for (const items of risingRuns(read.rows)) {
        screens.push({ kind: segment.kind, items, fill: read.fill });
      }
      first = read.first;
    }
    if (firstColumn === null && screens.slice(before).some((screen) => screen.items.some((item) => item.kind === "row"))) {
      firstColumn = first;
    }
  }
  return { screens, firstColumn };
}

/** The lines of each panel kind, merged screen by screen, with what the merging counted. */
function mergedBlocks(screens: readonly Screen[]): {
  blocks: Map<PanelKind, Line[]>;
  merged: Merged;
  hidden: number;
} {
  // The numbers are read across the whole copy first: whether they rise by one step decides how a
  // row that shows none is placed.
  const increment = regularIncrement(screens);
  // The numbers of one panel kind count something else than those of another, so each kind's lines
  // are one block, in the order the kinds first appear.
  const blocks = new Map<PanelKind, Line[]>();
  const merged: Merged = { duplicates: 0, conflicts: 0, holes: [] };
  for (const screen of screens) {
    const block = blocks.get(screen.kind) ?? [];
    blocks.set(screen.kind, block);
    const items = screen.kind === "ispf-browse" ? screen.items : numberRows(screen, increment);
    mergeScreen(block, items, merged, screen.kind);
  }
  let hidden = 0;
  for (const [kind, block] of blocks) {
    hidden += missingLines(block, merged.holes.filter((hole) => hole.kind === kind));
  }
  return { blocks, merged, hidden };
}
