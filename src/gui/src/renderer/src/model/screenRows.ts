/** Reads the rows of one copied screen: its title, its number field and the source text of each row. */

import { clipLine } from "./importModel";
import type { PanelKind, Segment, Item, Tally } from "./screenTypes";
import {
  INDICATOR_COLUMN,
  STATEMENT_END,
  UNBOUNDED,
  SHAPE_SHARE,
  EDIT_TITLE,
  BROWSE_TITLE,
  SEU_TITLE,
  MESSAGE_TITLE,
  COMMAND_ROW,
  FORMAT_ROW,
  KEY_LEGEND,
  ACTION_BAR,
  SEPARATOR,
  BROWSE_MARKER,
  BROWSE_SCALE,
  HIDDEN_FIELD,
  HIDDEN_LINES,
  EDIT_NUMBER,
  SEU_NUMBER,
  EDIT_COMMAND,
  EDIT_LABEL,
  SEU_COMMAND,
  PANEL_FIELD,
  EDIT_FLAGS,
  INSERTED,
  RECORD_SHAPE,
} from "./screenPatterns";

/** The nearest row with text from `index` on in the direction of `step`, or an empty row. */
export function filledRow(rows: readonly string[], index: number, step: 1 | -1): string {
  for (let at = index + step; at >= 0 && at < rows.length; at += step) {
    if ((rows[at] as string).trim() !== "") {
      return rows[at] as string;
    }
  }
  return "";
}

export function titleOf(rows: readonly string[], index: number): Omit<Segment, "rows"> | null {
  const row = rows[index] as string;
  const edit = EDIT_TITLE.exec(row);
  if (edit !== null) {
    const first = Number(edit[1]);
    return { kind: "ispf-edit", titled: true, first, width: Number(edit[2]) - first + 1, topLine: null };
  }
  const browse = BROWSE_TITLE.exec(row);
  if (browse !== null) {
    const first = Number(browse[2]);
    return {
      kind: "ispf-browse",
      titled: true,
      first,
      width: Number(browse[3]) - first + 1,
      topLine: Number(browse[1]),
    };
  }
  const seu = SEU_TITLE.exec(row);
  if (seu !== null) {
    const first = Number(seu[1]);
    return { kind: "seu", titled: true, first, width: Number(seu[2]) - first + 1, topLine: null };
  }
  const message = MESSAGE_TITLE.exec(row);
  // A data row can read the same way; a title row stands over the command row, or under the action
  // bar and its rule.
  const above = filledRow(rows, index, -1);
  if (message !== null && (COMMAND_ROW.test(filledRow(rows, index, 1)) || ACTION_BAR.test(above) || SEPARATOR.test(above))) {
    // The window comes from another title row of the kind, or from the text.
    const kind = (message[1] ?? "").toUpperCase() === "BROWSE" ? "ispf-browse" : "ispf-edit";
    return { kind, titled: false, first: 1, width: UNBOUNDED, topLine: null };
  }
  return null;
}

/**
 * Takes the action bar and the rule under it off the end of a segment. They are drawn above the
 * title row, so in a copy of several screens they arrive as the last rows of the screen before. A
 * rule is the panel's only under an action bar; elsewhere it is a row of the screen, which can be
 * source.
 */
export function dropPanelHead(rows: string[], tally: Tally): void {
  const ruled = SEPARATOR.test(rows[rows.length - 1] ?? "") && ACTION_BAR.test(rows[rows.length - 2] ?? "");
  const count = ruled ? 2 : ACTION_BAR.test(rows[rows.length - 1] ?? "") ? 1 : 0;
  rows.splice(rows.length - count, count);
  tally.chrome += count;
}

/**
 * Whether the number field sits at the left edge or one cell in, as most rows have it: the offset at
 * which more rows hold a field `reads` accepts. Null where no row holds one at either.
 */
export function fieldStart(rows: readonly string[], reads: (field: string) => boolean, width: number): number | null {
  let atEdge = 0;
  let oneIn = 0;
  for (const row of rows) {
    if (reads(row.slice(0, width)) && (row[width] ?? " ") === " ") {
      atEdge += 1;
    } else if (row.startsWith(" ") && reads(row.slice(1, width + 1)) && (row[width + 1] ?? " ") === " ") {
      oneIn += 1;
    }
  }
  return atEdge + oneIn === 0 ? null : oneIn > atEdge ? 1 : 0;
}

/**
 * Whether the windows of an untitled edit copy start at column 1. They do where the text reads as
 * fixed-format records — a blank or numbered sequence area, an indicator, then the statement — or
 * as JCL; a window the editor moved past the COBOL sequence numbers starts at column 7.
 */
export function startsAtColumnOne(windows: readonly string[]): boolean {
  const filled = windows.filter((window) => window.trim() !== "");
  if (filled.some((window) => window.startsWith("//"))) {
    return true;
  }
  const records = filled.filter(
    (window) => RECORD_SHAPE.test(window) && window.slice(INDICATOR_COLUMN).trim() !== "",
  );
  return filled.length > 0 && records.length / filled.length >= SHAPE_SHARE;
}

export interface FieldRow {
  readonly field: string;
  readonly numbered: boolean;
  readonly window: string;
  /** Set on the row that stands where the panel left this many lines out; it holds no line itself. */
  readonly skipped?: number;
  /** What a line command typed over the number left of it. */
  readonly remains?: string;
  /** The editor's flag the field shows, also under a command or label typed over its head; null for none. */
  readonly flag?: string | null;
  /** The field holds none of the forms this module knows, and the window holds text. */
  readonly unfamiliar?: boolean;
}

export interface Flag {
  readonly remains: string | null;
  readonly flag: string | null;
}

/**
 * Whether a number field marks a row of data that shows no number, what it left of the number, and
 * the editor's flag it shows, which a line command or a label typed over the head of the flag leaves
 * the rest of. Null for every other field: the row is the panel's own.
 */
export function flagOf(kind: PanelKind, field: string): Flag | null {
  if (kind === "seu") {
    if (/^'+$/.test(field)) {
      return { remains: null, flag: field };
    }
    const typed = SEU_COMMAND.exec(field);
    return typed === null ? null : { remains: typed[1] ?? null, flag: null };
  }
  if (EDIT_FLAGS.has(field)) {
    return { remains: null, flag: field };
  }
  if (EDIT_LABEL.test(field)) {
    return { remains: null, flag: null };
  }
  for (const flag of EDIT_FLAGS) {
    for (let cut = 1; cut < flag.length; cut++) {
      const typed = field.slice(0, cut);
      if (field.slice(cut) === flag.slice(cut) && (EDIT_LABEL.test(typed) || EDIT_COMMAND.test(typed))) {
        return { remains: null, flag };
      }
    }
  }
  const typed = EDIT_COMMAND.exec(field);
  return typed === null ? null : { remains: typed[1] === "" ? null : (typed[1] ?? null), flag: null };
}

/**
 * The number of a row whose number field a line command was typed over. The digits left in the field
 * are the end of the number, perhaps behind a count the command carries, and the numbered rows
 * around the row give the rest: the number that lies between them. In text with no title row
 * (`again`), a row whose digits complete to the number above it is that line on the next rectangle
 * copied. Null where no reading fits.
 */
export function keyFromRemains(
  remains: string,
  low: string | null,
  high: string | null,
  number: RegExp,
  again: boolean,
): string | null {
  const near = low ?? high;
  if (near === null) {
    return null;
  }
  const fits: string[] = [];
  let repeats = false;
  for (let cut = 0; remains.length - cut >= 2; cut++) {
    const tail = remains.slice(cut);
    if (tail.length > near.length) {
      continue;
    }
    const key = near.slice(0, near.length - tail.length) + tail;
    repeats ||= again && key === low;
    if (
      number.test(key) &&
      (low === null || Number(low) < Number(key)) &&
      (high === null || Number(key) < Number(high))
    ) {
      fits.push(key);
    }
  }
  fits.sort((one, other) => Number(one) - Number(other));
  // Beside the row above it, or, at the top of a screen, beside the row below.
  return (low === null ? fits[fits.length - 1] : fits[0]) ?? (repeats ? low : null);
}

/** The rows of an edit or SEU segment that hold source, with their number field cut off. */
export function fieldRows(
  segment: Segment,
  start: number,
  fieldWidth: number,
  dataStart: number,
  tally: Tally,
): FieldRow[] {
  const number = segment.kind === "seu" ? SEU_NUMBER : EDIT_NUMBER;
  const found: FieldRow[] = [];
  for (const row of segment.rows) {
    if (row.trim() === "") {
      continue;
    }
    const field = row.slice(start, start + fieldWidth);
    const window = clipLine(row, dataStart + 1, dataStart + segment.width).trimEnd();
    const fieldClosed = row.slice(0, start).trim() === "" && (row[start + fieldWidth] ?? " ") === " ";
    const hidden = HIDDEN_FIELD.test(field) ? HIDDEN_LINES.exec(row.slice(start + fieldWidth)) : null;
    if (hidden !== null) {
      tally.chrome += 1;
      found.push({ field, numbered: false, window: "", skipped: Number(hidden[1]) });
    } else if (COMMAND_ROW.test(row) || FORMAT_ROW.test(row) || KEY_LEGEND.test(row)) {
      tally.chrome += 1;
    } else if (fieldClosed && number.test(field)) {
      found.push({ field, numbered: true, window });
    } else {
      const flag = fieldClosed ? flagOf(segment.kind, field) : null;
      if (flag === null) {
        // A field of an unfamiliar form over a window with text is kept until the data area is known.
        if (window === "" || PANEL_FIELD.test(field)) {
          tally.chrome += 1;
        } else {
          found.push({ field, numbered: false, window, flag: field, unfamiliar: true });
        }
      } else if (window === "" && flag.flag !== null && INSERTED.test(flag.flag)) {
        // A row marked as inserted with nothing in its window is one the editor opened for typing. A
        // flagged, labelled or command row with an empty window is a blank line of the source.
        tally.chrome += 1;
      } else {
        tally.unnumbered += 1;
        found.push({ field, numbered: false, window, remains: flag.remains ?? undefined, flag: flag.flag });
      }
    }
  }
  // Inside the data area, between the first and the last row the panel numbered or flagged, a row of
  // an unfamiliar field is a line of the source, placed by its neighbours; outside it, a row of the
  // panel's.
  let first = found.length;
  let last = -1;
  found.forEach((row, index) => {
    if (row.unfamiliar !== true && row.skipped === undefined) {
      first = Math.min(first, index);
      last = index;
    }
  });
  return found.filter((row, index) => {
    if (row.unfamiliar !== true) {
      return true;
    }
    const inside = index > first && index < last;
    if (inside) {
      tally.unnumbered += 1;
    } else {
      tally.chrome += 1;
    }
    return inside;
  });
}

export function editOrSeuRows(
  segment: Segment,
  start: number,
  tally: Tally,
  headless: boolean,
): { rows: Item[]; first: number; fill: boolean } {
  const fieldWidth = segment.kind === "seu" ? 7 : 6;
  // The scale row, where the copy holds one, says exactly where the window starts.
  const scaleRow = segment.rows.find((row) => row.slice(start, start + fieldWidth) === "=COLS>");
  // The scale opens with "-", or with "+" or a digit where the window starts on a multiple of five.
  const scale = scaleRow === undefined ? -1 : scaleRow.slice(start + fieldWidth).search(/\S/);
  const dataStart = scale >= 0 ? start + fieldWidth + scale : start + fieldWidth + 1;

  const found = fieldRows(segment, start, fieldWidth, dataStart, tally);
  const first =
    segment.titled || segment.kind === "seu"
      ? segment.first
      : startsAtColumnOne(found.filter((row) => row.skipped === undefined).map((row) => row.window))
        ? 1
        : INDICATOR_COLUMN;

  const number = segment.kind === "seu" ? SEU_NUMBER : EDIT_NUMBER;
  const keys: (string | null)[] = found.map((row) => (row.numbered ? row.field : null));
  found.forEach((row, index) => {
    if (row.remains !== undefined) {
      const low = keys.slice(0, index).reverse().find((key) => key !== null) ?? null;
      const high = found.slice(index + 1).find((later) => later.numbered)?.field ?? null;
      keys[index] = keyFromRemains(row.remains, low, high, number, headless);
    }
  });

  const to = first + segment.width - 1;
  const rows: Item[] = found.map((row, index): Item => {
    if (row.skipped !== undefined) {
      return { kind: "skip", count: row.skipped, numbers: null };
    }
    const key = keys[index] ?? null;
    return {
      kind: "row",
      key,
      shown: key !== null,
      text: (" ".repeat(first - 1) + row.window).trimEnd(),
      from: first,
      to,
      inserted: key === null && row.flag !== undefined && row.flag !== null && INSERTED.test(row.flag),
      // A label, an error flag or a line command marks the line and leaves its text as it was.
      kept: row.flag === null || row.flag === "==ERR>",
    };
  });
  // A window from the indicator to the end of area B is the one COBOL numbering gives, and its
  // number field shows the sequence area.
  const fill =
    segment.kind === "ispf-edit" &&
    first === INDICATOR_COLUMN &&
    (!segment.titled || segment.first + segment.width - 1 === STATEMENT_END);
  return { rows, first, fill };
}

/** Whether the row is the column-identification line of a browse display: the row under the command row. */
export function isScale(rows: readonly string[], index: number): boolean {
  return BROWSE_SCALE.test(rows[index] ?? "") && COMMAND_ROW.test(rows[index - 1] ?? "");
}

/**
 * The screens of a browse segment. A segment whose title row gave no line number can hold one
 * screen after another: a command row or a Top of Data marker that follows rows of data opens the
 * next one.
 */
export function browseScreens(segment: Segment, tally: Tally): Item[][] {
  const parts: string[][] = [[]];
  let opened = false;
  segment.rows.forEach((row, index) => {
    const command = COMMAND_ROW.test(row);
    const top = (BROWSE_MARKER.exec(row)?.[1] ?? "").toLowerCase() === "top";
    if (segment.topLine === null && opened && (command || top)) {
      parts.push([]);
      opened = false;
    }
    (parts[parts.length - 1] as string[]).push(row);
    opened ||= !(command || top || row.trim() === "" || isScale(segment.rows, index));
  });
  return parts.map((part) => browseRows(segment, part, tally));
}

/**
 * Whether the row is a row of the key legend: two or more key settings, or one directly under a
 * command row the panel puts at the bottom. A single setting elsewhere can be a line of the data.
 */
export function isLegend(rows: readonly string[], index: number): boolean {
  const row = rows[index] ?? "";
  return (
    KEY_LEGEND.test(row) &&
    ((row.match(/(?:^|\s)P?F\d{1,2}=\S/g) ?? []).length >= 2 || COMMAND_ROW.test(rows[index - 1] ?? ""))
  );
}

export function browseRows(segment: Segment, screen: readonly string[], tally: Tally): Item[] {
  // The key legend stands in the block after the data, with blank rows and a command row the panel
  // puts at the bottom.
  const trailing = (index: number): boolean =>
    (screen[index] ?? "").trim() === "" || COMMAND_ROW.test(screen[index] ?? "") || isLegend(screen, index);
  let after = screen.length;
  while (after > 0 && trailing(after - 1)) {
    after -= 1;
  }
  const rows: Item[] = [];
  let offset = 0;
  for (let index = 0; index < screen.length; index++) {
    const row = screen[index] as string;
    // The scale takes a row of the screen and no line of the data, so the offset stays where it is.
    if (COMMAND_ROW.test(row) || (index >= after && isLegend(screen, index)) || isScale(screen, index)) {
      tally.chrome += 1;
      continue;
    }
    const marker = BROWSE_MARKER.exec(row);
    if (marker !== null) {
      tally.chrome += 1;
      if ((marker[1] ?? "").toLowerCase() === "bottom") {
        break;
      }
      offset += 1;
      continue;
    }
    const key = segment.topLine === null ? null : String(segment.topLine + offset);
    offset += 1;
    rows.push({
      kind: "row",
      key,
      shown: key !== null,
      text: (" ".repeat(segment.first - 1) + clipLine(row, 1, segment.width)).trimEnd(),
      from: segment.first,
      to: segment.first + segment.width - 1,
      inserted: false,
      kept: true,
    });
  }
  return rows;
}
