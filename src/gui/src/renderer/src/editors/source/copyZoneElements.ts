/** The elements of one COPY expansion zone: its header, its lines and their numbers. */

import type * as monacoApi from "monaco-editor/editor/editor.api";
import type { CopyExpansion } from "../../../../shared/ipc";
import { text } from "../../i18n/text";

/** One expansion as it stands on screen: its own elements, and the zone Monaco lays out. */
export interface Zone {
  readonly expansion: CopyExpansion;
  readonly toggle: HTMLButtonElement;
  readonly lines: HTMLElement;
  readonly numbers: HTMLElement;
  /** Says, beside the path, when what was written is still to be read into the table. */
  readonly note: HTMLElement;
  readonly delegate: monacoApi.editor.IViewZone;
  /** The id the view-zone accessor gave it, empty until it has been added. */
  id: string;
  collapsed: boolean;
}

/** The copybook a line comes from: its own where a nested COPY brought it in. */
function pathOf(expansion: CopyExpansion, line: CopyExpansion["lines"][number]): string {
  return line.copybookPath ?? expansion.copybookPath;
}

/**
 * The header line of a zone, one line per copybook line, and one more wherever the lines pass from
 * one copybook to another: a nested COPY's lines are numbered in their own copybook, so each such
 * run is headed by the path its numbers count in.
 */
export function zoneHeight(expansion: CopyExpansion, collapsed: boolean): number {
  if (collapsed) {
    return 1;
  }
  let rows = 1;
  let current = expansion.copybookPath;
  for (const line of expansion.lines) {
    const path = pathOf(expansion, line);
    if (path !== current) {
      rows += 1;
      current = path;
    }
    rows += 1;
  }
  return rows;
}

/**
 * Builds one expansion's elements once. Collapsing only hides the lines, so
 * the control the reader just pressed is still there — and still focused — afterwards.
 */
export function buildZone(expansion: CopyExpansion, onToggle: () => void): Zone {
  const root = document.createElement("div");
  root.className = "ci-copy";
  root.dataset.testid = `copy-zone-${expansion.copyStatementLine}`;

  const { header, toggle, note } = zoneHeader(expansion, onToggle);

  // The zone's own node starts at the content's left edge, so the copybook's line numbers go in the
  // margin node beside it, under the source's line numbers, and its text lines up with the source.
  const margin = document.createElement("div");
  margin.className = "ci-copy-margin";
  const head = document.createElement("div");
  head.className = "ci-copy-margin__head";

  const { lines, numbers } = zoneLines(expansion);

  root.appendChild(header);
  root.appendChild(lines);
  margin.appendChild(head);
  margin.appendChild(numbers);

  const zone: Zone = {
    expansion,
    toggle,
    lines,
    numbers,
    note,
    delegate: {
      afterLineNumber: expansion.copyStatementLine,
      heightInLines: zoneHeight(expansion, false),
      domNode: root,
      marginDomNode: margin,
    },
    id: "",
    collapsed: false,
  };
  paint(zone);
  return zone;
}

/** Puts the zone's own state onto its elements. */
export function paint(zone: Zone): void {
  zone.toggle.textContent = zone.collapsed ? text.copyExpansion.expand : text.copyExpansion.collapse;
  zone.toggle.setAttribute("aria-expanded", zone.collapsed ? "false" : "true");
  zone.lines.hidden = zone.collapsed;
  zone.numbers.hidden = zone.collapsed;
}

/** A zone's header: the toggle, the path the COPY resolved to, and the note. */
function zoneHeader(
  expansion: CopyExpansion,
  onToggle: () => void,
): { header: HTMLElement; toggle: HTMLButtonElement; note: HTMLElement } {
  const header = document.createElement("div");
  header.className = "ci-copy__header";

  const toggle = document.createElement("button");
  toggle.type = "button";
  toggle.className = "ci-copy__toggle";
  toggle.setAttribute("aria-label", text.copyExpansion.toggleLabel(expansion.copybookName));
  toggle.dataset.testid = `copy-zone-toggle-${expansion.copyStatementLine}`;
  toggle.addEventListener("click", onToggle);
  header.appendChild(toggle);

  // The source line above the zone already reads "COPY <name>."; the header says only where it
  // resolved to.
  const path = document.createElement("span");
  path.className = "ci-copy__path";
  path.textContent = expansion.copybookPath;
  header.appendChild(path);

  const note = document.createElement("span");
  note.className = "ci-copy__note";
  note.dataset.testid = `copy-zone-note-${expansion.copyStatementLine}`;
  note.hidden = true;
  header.appendChild(note);
  return { header, toggle, note };
}

/** A zone's copybook lines and their numbers, with a path line wherever the copybook changes. */
function zoneLines(expansion: CopyExpansion): { lines: HTMLElement; numbers: HTMLElement } {
  const numbers = document.createElement("div");
  const lines = document.createElement("div");
  lines.className = "ci-copy__lines";
  let current = expansion.copybookPath;
  for (const line of expansion.lines) {
    const from = pathOf(expansion, line);
    if (from !== current) {
      current = from;
      const gap = document.createElement("div");
      gap.className = "ci-copy__number";
      gap.textContent = "\u00a0";
      numbers.appendChild(gap);
      const label = document.createElement("div");
      label.className = "ci-copy__line ci-copy__line--path";
      label.textContent = from;
      lines.appendChild(label);
    }
    const number = document.createElement("div");
    number.className = "ci-copy__number";
    number.textContent = String(line.copybookLine);
    numbers.appendChild(number);
    const row = document.createElement("div");
    row.className = "ci-copy__line";
    const body = document.createElement("span");
    body.className = "ci-copy__text";
    body.textContent = line.text;
    row.appendChild(body);
    lines.appendChild(row);
  }
  return { lines, numbers };
}
