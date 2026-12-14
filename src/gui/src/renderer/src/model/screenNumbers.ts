/** The line numbers of the rows: their values, the step they rise by and the runs they rise in. */

import { SEQUENCE_COLUMNS } from "./columns";
import type { PanelKind, Row, Item, Screen } from "./screenTypes";
import { EDIT_NUMBER, SEU_NUMBER } from "./screenPatterns";

/** The value of a line number as a whole number: an SEU number counts in hundredths. */
export function keyValue(key: string): number {
  return Number(key.replace(".", ""));
}

/** The number field of an edit or SEU panel that shows `value`, or null where the field cannot hold it. */
export function keyOf(kind: PanelKind, value: number): string | null {
  const digits = String(value).padStart(6, "0");
  const key = kind === "seu" ? `${digits.slice(0, -2)}.${digits.slice(-2)}` : digits;
  return value > 0 && (kind === "seu" ? SEU_NUMBER : EDIT_NUMBER).test(key) ? key : null;
}

/**
 * The step by which the numbers of the edit and SEU screens rise, where every two numbered rows that
 * stand next to each other differ by the same one. Null where they differ by more than one step or
 * no two numbered rows stand together.
 */
export function regularIncrement(screens: readonly Screen[]): number | null {
  const steps = new Set<number>();
  for (const screen of screens.filter((one) => one.kind !== "ispf-browse")) {
    screen.items.forEach((item, index) => {
      const next = screen.items[index + 1];
      if (item.kind === "row" && item.key !== null && next?.kind === "row" && next.key !== null) {
        steps.add(keyValue(next.key) - keyValue(item.key));
      }
    });
  }
  return steps.size === 1 ? ([...steps][0] as number) : null;
}

/**
 * Gives the rows of an edit or SEU screen that show no number the number their place gives them,
 * where the numbers rise by a regular `increment`: after numbered row K the j-th row is
 * K + j·increment, and rows ahead of the first numbered row count back from it. The rows between two
 * numbered rows take numbers only where they and the lines left out among them fill exactly the
 * numbers between the two; rows around a line just inserted keep none. The numbers of rows ahead of
 * the first numbered row or after the last are guesses, which the merge checks against the lines'
 * text. A place where lines were left out takes the numbers after the numbered row before it, or
 * before the one after it. Where the number field shows the sequence area, a numbered row has its
 * number there.
 */
export function numberRows(screen: Screen, increment: number | null): Item[] {
  const items = screen.items;
  const keys = items.map((item) => (item.kind === "row" ? item.key : null));
  const guessed = items.map(() => false);
  const anchors = keys.flatMap((key, index) => (key === null ? [] : [index]));
  const bounds = [-1, ...anchors, items.length];
  for (let gap = 0; increment !== null && anchors.length > 0 && gap + 1 < bounds.length; gap++) {
    const low = bounds[gap] as number;
    const high = bounds[gap + 1] as number;
    const between = items.slice(low + 1, high);
    if (between.length === 0 || between.some((item) => item.kind === "row" && item.inserted)) {
      continue;
    }
    const span = between.reduce((sum, item) => sum + (item.kind === "skip" ? item.count : 1), 0);
    const base =
      low >= 0 ? keyValue(keys[low] as string) : keyValue(keys[high] as string) - (span + 1) * increment;
    if (low >= 0 && high < items.length && keyValue(keys[high] as string) !== base + (span + 1) * increment) {
      continue;
    }
    let value = base;
    const given = between.map((item) => {
      value += (item.kind === "skip" ? item.count : 1) * increment;
      return item.kind === "skip" ? undefined : keyOf(screen.kind, value);
    });
    if (given.every((key) => key !== null)) {
      given.forEach((key, offset) => {
        keys[low + 1 + offset] = key ?? null;
        guessed[low + 1 + offset] = low < 0 || high === items.length;
      });
    }
  }
  return items.map((item, index): Item => {
    if (item.kind === "skip") {
      const before = keys[index - 1] ?? null;
      const after = keys[index + 1] ?? null;
      const first =
        increment === null
          ? null
          : before !== null
            ? keyValue(before) + increment
            : after !== null
              ? keyValue(after) - item.count * increment
              : null;
      const numbers =
        first === null || increment === null
          ? null
          : Array.from({ length: item.count }, (_, offset) => first + offset * increment);
      return { ...item, numbers };
    }
    const key = keys[index] ?? null;
    const numbered: Row =
      key !== null && screen.fill
        ? { ...item, key, text: (key + item.text.slice(SEQUENCE_COLUMNS)).trimEnd(), from: 1 }
        : { ...item, key };
    return guessed[index] ? { ...numbered, withoutNumber: item } : numbered;
  });
}

/**
 * The parts of one screen's rows in which the numbers rise. Text with no title row can hold one
 * screen after another, and a number that falls back is where the next one starts.
 */
export function risingRuns(items: readonly Item[]): Item[][] {
  const runs: Item[][] = [[]];
  let last: number | null = null;
  for (const item of items) {
    if (item.kind === "row" && item.key !== null) {
      const value = Number(item.key);
      if (last !== null && value <= last) {
        runs.push([]);
      }
      last = value;
    }
    (runs[runs.length - 1] as Item[]).push(item);
  }
  return runs;
}
