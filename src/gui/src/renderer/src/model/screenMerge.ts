/** Lays the rows of each screen over the lines the screens before it gave. */

import { clipLine, displayWidth } from "./importModel";
import type { PanelKind, Row, Item, Line, Hole, Merged } from "./screenTypes";
import { keyValue } from "./screenNumbers";

/**
 * Whether a row holds the text of a line in the record columns both cover. A row that shows a flag
 * in a window from the indicator covers the window alone, so the sequence area stays out of it.
 */
export function sameColumns(line: Line, row: Row): boolean {
  if (line.from === row.from && line.to === row.to) {
    // Both cover the same columns, so the texts compare as they stand.
    return line.text === row.text;
  }
  const from = Math.max(line.from, row.from);
  const to = Math.min(line.to, row.to);
  return clipLine(line.text, from, to).trimEnd() === clipLine(row.text, from, to).trimEnd();
}

export function padCells(text: string, width: number): string {
  return text + " ".repeat(Math.max(0, width - displayWidth(text)));
}

/** Puts the row's columns into the line; the line keeps what it has on either side of them. */
export function overlay(line: Line, row: Row): void {
  const ahead = clipLine(line.text, 1, row.from - 1);
  const own = clipLine(row.text, row.from, row.to);
  const behind = clipLine(line.text, row.to + 1, Infinity);
  line.text = (
    padCells(ahead, row.from - 1) +
    (behind === "" ? own : padCells(own, row.to - row.from + 1)) +
    behind
  ).trimEnd();
  line.from = Math.min(line.from, row.from);
  line.to = Math.max(line.to, row.to);
}

/** What a later screen's row does to the line it repeats: the later text is the one kept in the row's columns. */
export function lay(line: Line, row: Row, result: Merged): void {
  if (sameColumns(line, row)) {
    result.duplicates += 1;
  } else {
    result.conflicts += 1;
  }
  overlay(line, row);
}

/**
 * Whether a row that shows no number and took none from the numbering repeats a line by its text.
 * Such rows come where the numbers rise unevenly, where a number guessed from the row's place at the
 * edge of its screen named a line of other text, and on a screen with no numbered row. A label, an
 * error flag or a line command leaves the line's text as it was, so such a row can repeat any line.
 * A changed row repeats only a line whose number no screen showed: a line that showed its number on
 * an earlier screen and shows the change flag on a later one was changed in between. A browse line
 * number counts lines from the top, so a browse row can repeat any browse line.
 */
export function repeats(line: Line | undefined, row: Row): boolean {
  return line !== undefined && (row.kept || !line.shown) && sameColumns(line, row);
}

/** How many rows at the head of `rows` repeat, by their text, the lines that end at `end`. */
export function sharedByText(lines: readonly Line[], end: number, rows: readonly Row[]): number {
  let shared = Math.min(end, rows.length);
  for (; shared > 0; shared--) {
    const from = end - shared;
    if (rows.slice(0, shared).every((row, index) => repeats(lines[from + index], row))) {
      break;
    }
  }
  return shared;
}

/**
 * Where a screen with no numbered row repeats a run of the lines whole: the last such place, taking
 * first a run whose lines have no number or a guessed one. -1 where no run repeats them all.
 */
export function runAt(lines: readonly Line[], rows: readonly Row[]): number {
  let numbered = -1;
  for (let at = lines.length - rows.length; at >= 0 && rows.length > 0; at--) {
    const run = lines.slice(at, at + rows.length);
    if (rows.every((row, index) => repeats(run[index], row))) {
      if (run.every((line) => line.key === null || line.tentative)) {
        return at;
      }
      numbered = numbered < 0 ? at : numbered;
    }
  }
  return numbered;
}

/**
 * Lays one screen over the lines the screens before it gave.
 *
 * `lines` are those of the screen's panel kind alone. A numbered row is the line of that number:
 * where the lines hold it already it is kept once, with the later text in the columns the row covers
 * where the two copies differ, and where they hold no such number it goes in ahead of the first
 * greater number, so a screen copied out of turn, or after lines were excluded from the display,
 * lands where its numbers say. A number guessed from a row's place at the edge of its screen only
 * finds a line: where that line holds other text, the row is placed as one with no number, and a
 * numbered row that meets a line with a guessed number and other text takes the number from it.
 *
 * A row that shows no number and took none from the numbering is placed by the numbered
 * rows around it: it stands for the line at its place between them. A row the editor marks as newly
 * inserted is a line of its own unless the line at its place has its text. Rows ahead of the first
 * numbered row count back from it, up to a place where an earlier screen left lines out, and rows
 * of a screen with no numbered row at all repeat the last lines only by their text.
 */
export function mergeScreen(lines: Line[], screen: readonly Item[], result: Merged, kind: PanelKind): void {
  const next = screen.map((item) => {
    if (item.kind !== "row" || item.withoutNumber === undefined) {
      return item;
    }
    const line = lines.find((one) => one.key === item.key);
    return line === undefined || sameColumns(line, item) ? item : item.withoutNumber;
  });
  const merge = new ScreenMerge(lines, next, result);
  const anchors: number[] = [];
  const unnumbered: number[] = [];
  next.forEach((item, index) => {
    if (item.kind === "row") {
      (item.key === null ? unnumbered : anchors).push(index);
    }
  });

  const whole = anchors.length === 0 ? runAt(lines, unnumbered.map((index) => next[index] as Row)) : -1;
  if (whole >= 0) {
    // The screen repeats a run of the lines, wherever among them it stands.
    unnumbered.forEach((index, order) => merge.over(index, lines[whole + order] as Line));
  } else if (anchors.length === 0) {
    merge.placeUnnumbered(unnumbered, kind);
  } else {
    const firstFound = merge.placeNumbered(anchors);
    merge.placeAhead(anchors, firstFound);
    merge.placeAfter(anchors);
  }
  merge.recordHoles(kind);
}

/** The rows of one screen being laid over the lines, and the line each row became. */
class ScreenMerge {
  /** The line each row of the screen became. */
  private readonly held: (Line | null)[];

  constructor(
    private readonly lines: Line[],
    private readonly next: readonly Item[],
    private readonly result: Merged,
  ) {
    this.held = next.map(() => null);
  }

  private rowAt(index: number): Row | null {
    const item = this.next[index];
    return item !== undefined && item.kind === "row" ? item : null;
  }

  private add(index: number, at: number): void {
    const row = this.next[index] as Row;
    const line: Line = {
      key: row.key,
      shown: row.shown,
      text: row.text,
      from: row.from,
      to: row.to,
      tentative: row.withoutNumber !== undefined,
      inserted: row.inserted,
    };
    this.lines.splice(at, 0, line);
    this.held[index] = line;
  }

  over(index: number, line: Line): void {
    const row = this.next[index] as Row;
    lay(line, row, this.result);
    line.tentative &&= row.key === null || row.withoutNumber !== undefined;
    line.shown ||= row.shown;
    this.held[index] = line;
  }

  /** Lays the rows that repeat, by text, the lines ending at `end` over them, and adds the rest there. */
  private byText(indices: readonly number[], end: number): void {
    const shared = sharedByText(this.lines, end, indices.map((index) => this.next[index] as Row));
    indices.forEach((index, order) => {
      if (order < shared) {
        this.over(index, this.lines[end - shared + order] as Line);
      } else {
        this.add(index, end + order - shared);
      }
    });
  }

  /** A screen with no numbered row, whose rows repeat the last lines only by their text. */
  placeUnnumbered(unnumbered: readonly number[], kind: PanelKind): void {
    const lines = this.lines;
    // A browse screen copied with no title can end on the emulator's blank rows. Where the next
    // screen repeats the lines ahead of them, they stood between the two and are dropped.
    let blank = lines.length;
    while (kind === "ispf-browse" && blank > 0 && (lines[blank - 1] as Line).key === null && (lines[blank - 1] as Line).text === "") {
      blank -= 1;
    }
    if (blank < lines.length && sharedByText(lines, blank, unnumbered.map((index) => this.next[index] as Row)) > 0) {
      lines.splice(blank);
    }
    this.byText(unnumbered, lines.length);
  }

  /**
   * The numbered rows first: each is found among the lines or takes its place among them. True
   * when the first of them repeats a line.
   */
  placeNumbered(anchors: readonly number[]): boolean {
    let firstFound = false;
    let cursor = 0;
    anchors.forEach((index, order) => {
      const row = this.next[index] as Row;
      let at = this.lines.findIndex((line) => line.key === row.key);
      const guessed = this.lines[at];
      if (guessed !== undefined && guessed.tentative && !sameColumns(guessed, row)) {
        // The line's number was guessed from its place, and the line of that number reads otherwise.
        guessed.key = null;
        guessed.shown = false;
        guessed.tentative = false;
        at = -1;
      }
      let found = at >= 0;
      if (found) {
        this.over(index, this.lines[at] as Line);
      } else {
        ({ at, found } = this.placeNew(index, order, cursor));
      }
      firstFound ||= order === 0 && found;
      cursor = at + 1;
    });
    return firstFound;
  }

  /**
   * A numbered row the lines do not hold under its number: the line of its text where a witness
   * says it is that line, else a new line ahead of the first greater number.
   */
  private placeNew(index: number, order: number, cursor: number): { at: number; found: boolean } {
    const lines = this.lines;
    const row = this.next[index] as Row;
    const value = keyValue(row.key as string);
    let end = lines.findIndex(
      (line, position) => position >= cursor && line.key !== null && keyValue(line.key) > value,
    );
    end = end < 0 ? lines.length : end;
    let from = end;
    while (from > cursor && (lines[from - 1] as Line).key === null) {
      from -= 1;
    }
    // After RESET a line shown with a flag before comes back under its number. That reading
    // needs a witness, or a line of the same text that follows a flagged one would be lost: the
    // numbered row beside it on this screen has to be the numbered line beside the flagged
    // lines.
    const before = this.rowAt(index - 1);
    const after = this.rowAt(index + 1);
    const witnessed =
      (after !== null && after.key !== null && lines[end]?.key === after.key) ||
      (before !== null && before.key !== null && from > 0 && lines[from - 1]?.key === before.key);
    // A line typed in on an earlier screen takes its number when Enter is pressed: where it is the
    // last line so far, the first numbered row of the next screen, greater than every number,
    // with its text is that line.
    const last = lines[lines.length - 1];
    const entered =
      order === 0 && end === lines.length && last !== undefined && last.inserted && sameColumns(last, row);
    let same = entered ? lines.length - 1 : -1;
    for (let position = from; witnessed && position < end && same < 0; position++) {
      same = sameColumns(lines[position] as Line, row) ? position : -1;
    }
    if (same >= 0) {
      const line = lines[same] as Line;
      line.key = row.key;
      line.shown ||= row.shown;
      line.tentative = row.withoutNumber !== undefined;
      line.inserted = false;
      overlay(line, row);
      this.result.duplicates += 1;
      this.held[index] = lines[same] as Line;
      return { at: same, found: true };
    }
    this.add(index, end);
    return { at: end, found: false };
  }

  /** The rows ahead of the first numbered one. */
  placeAhead(anchors: readonly number[], firstFound: boolean): void {
    const lines = this.lines;
    const first = lines.indexOf(this.held[anchors[0] as number] as Line);
    const ahead = this.next.slice(0, anchors[0]).map((_, index) => index);
    if (firstFound) {
      // The numbered row repeats a line, so each row ahead of it stands for the line that far
      // ahead, as far back as the lines run on without a place where lines were left out.
      let at = first - 1;
      for (const index of [...ahead].reverse()) {
        const item = this.next[index] as Item;
        if (item.kind === "skip") {
          at -= item.count;
          continue;
        }
        const line = lines[at];
        const joined = line !== undefined && !this.result.holes.some((hole) => hole.after === lines[at + 1]);
        if (joined && (!item.inserted || sameColumns(line, item))) {
          this.over(index, line);
          at -= 1;
        } else {
          this.add(index, Math.max(at + 1, 0));
        }
      }
    } else {
      // The numbered row is new to the lines, so what is ahead of it repeats lines only by text.
      this.byText(
        ahead.filter((index) => this.rowAt(index) !== null),
        first,
      );
    }
  }

  /** The rows after each numbered one, up to the next numbered one or the end of the screen. */
  placeAfter(anchors: readonly number[]): void {
    const lines = this.lines;
    anchors.forEach((index, order) => {
      const last = anchors[order + 1] ?? this.next.length;
      let at = lines.indexOf(this.held[index] as Line) + 1;
      const following = anchors[order + 1] === undefined ? null : this.held[anchors[order + 1] as number];
      let end = Math.max(following === null ? lines.length : lines.indexOf(following as Line), at);
      for (let position = index + 1; position < last; position++) {
        const item = this.next[position] as Item;
        if (item.kind === "skip") {
          at = Math.min(end, at + item.count);
        } else if (at < end && (!item.inserted || sameColumns(lines[at] as Line, item))) {
          this.over(position, lines[at] as Line);
          at += 1;
        } else {
          this.add(position, at);
          at += 1;
          end += 1;
        }
      }
    });
  }

  /** Where this screen left lines out, between the lines its rows on either side became. */
  recordHoles(kind: PanelKind): void {
    this.next.forEach((item, index) => {
      if (item.kind !== "skip") {
        return;
      }
      const before = this.held.slice(0, index).reverse().find((line) => line !== null) ?? null;
      const after = this.held.slice(index + 1).find((line) => line !== null) ?? null;
      if (!this.result.holes.some((hole) => hole.kind === kind && hole.before === before && hole.after === after)) {
        this.result.holes.push({ before, after, count: item.count, kind, numbers: item.numbers });
      }
    });
  }
}

/**
 * The lines of one panel kind the screens left out of their display and no screen showed: what the
 * copy lacks. Where the numbering gives a place's lines their numbers, each number no line holds
 * counts once, however many screens left it out. Elsewhere a place counts its lines less those the
 * screens put there.
 */
export function missingLines(lines: readonly Line[], holes: readonly Hole[]): number {
  const shown = new Set(lines.flatMap((line) => (line.key === null ? [] : [keyValue(line.key)])));
  const absent = new Set<number>();
  let missing = 0;
  for (const hole of holes) {
    if (hole.numbers !== null) {
      for (const value of hole.numbers.filter((one) => !shown.has(one))) {
        absent.add(value);
      }
    } else {
      missing += Math.max(0, hole.count - linesAt(lines, holes, hole));
    }
  }
  return missing + absent.size;
}

/**
 * How many lines the screens put where a place left lines out: those between its two lines, or, at
 * the edge of a screen, those another screen put directly before the line after the place (or after
 * the line before it), back to the next place lines were left out or the end of the lines.
 */
export function linesAt(lines: readonly Line[], holes: readonly Hole[], hole: Hole): number {
  if (hole.before !== null && hole.after !== null) {
    return lines.indexOf(hole.after) - lines.indexOf(hole.before) - 1;
  }
  // Each other place stands between two lines: ahead of the index this gives.
  const places = holes
    .filter((other) => other !== hole)
    .flatMap((other) => [
      ...(other.after === null ? [] : [lines.indexOf(other.after)]),
      ...(other.before === null ? [] : [lines.indexOf(other.before) + 1]),
    ]);
  if (hole.after !== null) {
    const at = lines.indexOf(hole.after);
    return at - Math.max(0, ...places.filter((place) => place <= at));
  }
  if (hole.before !== null) {
    const at = lines.indexOf(hole.before);
    return Math.min(lines.length, ...places.filter((place) => place > at)) - at - 1;
  }
  return 0;
}
