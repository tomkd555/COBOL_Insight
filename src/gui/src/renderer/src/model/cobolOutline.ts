import { RESERVED_WORDS } from "../vendor/monarch";
import { FIXED_OFFSETS } from "./columns";
import type {
  OutlineKind,
  FoldRange,
  CobolOutline,
  AreaOffsets,
  OpenNode,
  Candidate,
  Block,
} from "./cobolOutlineTypes";
import {
  DIVISION_HEADER,
  NEVER_A_NAME,
  DIVISION_NAMES,
  BLOCK_VERBS,
  INLINE_PERFORM,
  THRU_WORDS,
  TOKEN,
  ASCII_ONLY,
} from "./cobolWords";
import { outlineRefs } from "./outlineRefs";

export type {
  OutlineKind,
  OutlineNode,
  FoldRange,
  OutlineRef,
  CobolOutline,
  AreaOffsets,
} from "./cobolOutlineTypes";

/** The key of a node: its name, with the section's in front for a paragraph of a section. */
export function outlineKey(name: string, section: string | null): string {
  return section === null ? name : `${section}/${name}`;
}

/**
 * Reads the outline, the folding ranges and the references. `offsetsOf` gives the area offsets of a
 * line that holds double-byte characters, where the areas are byte columns; without it every line is
 * read at the fixed character offsets.
 */
export function scanCobol(
  lines: readonly string[],
  offsetsOf?: (line: string) => AreaOffsets,
): CobolOutline {
  const nodes: OpenNode[] = [];
  const folds: FoldRange[] = [];
  const candidates: Candidate[] = [];

  // A text with no division header is a member copied into a procedure division or a data
  // division; read as procedure, a data member yields nothing, since a level number names nothing.
  const hasDivision = lines.some((line) => DIVISION_HEADER.test(line));
  let division = hasDivision ? "" : "PROCEDURE";

  let openDivision: OpenNode | null = null;
  let openDeclaratives: OpenNode | null = null;
  let openSection: OpenNode | null = null;
  let openParagraph: OpenNode | null = null;
  let dataEntryStart = 0;
  /** The last line that held code, which is where a node closed by the next header ends. */
  let lastCode = 0;
  let commentRunStart = 0;
  let previousWasComment = false;

  let blocks: Block[] = [];
  let inExec = false;
  let literalOpen = false;
  /** PERFORM waiting for the words after it to say whether its statements are in line. */
  let perform: { line: number; words: string[] } | null = null;
  let lastCandidate: Candidate | null = null;
  let qualifying = false;
  /** Whether the next name is a procedure's: one name, or a list of them after GO TO. */
  let naming: "one" | "list" | null = null;
  /** Whether the words belong to an ALTER statement, whose names are all procedures'. */
  let altering = false;
  /** The word before the one in hand, kept across lines and let go at a period. */
  let previousWord = "";

  let rootKey: string | null = null;
  let rootSettled = false;
  /** A PROCEDURE DIVISION header whose USING phrase runs on: its sentence is still open. */
  let headerOpen = false;

  const close = (node: OpenNode | null): void => {
    if (node === null) {
      return;
    }
    node.endLine = Math.max(node.startLine, lastCode);
    if (node.endLine > node.startLine) {
      folds.push({ start: node.startLine, end: node.endLine, comment: false });
    }
  };
  const closeDataEntry = (): void => {
    if (dataEntryStart > 0 && lastCode > dataEntryStart) {
      folds.push({ start: dataEntryStart, end: lastCode, comment: false });
    }
    dataEntryStart = 0;
  };
  const closeParagraph = (): void => {
    close(openParagraph);
    openParagraph = null;
  };
  const closeSection = (): void => {
    closeParagraph();
    close(openSection);
    openSection = null;
    closeDataEntry();
  };
  const closeDivision = (): void => {
    closeSection();
    close(openDeclaratives);
    openDeclaratives = null;
    close(openDivision);
    openDivision = null;
  };
  const open = (kind: OutlineKind, name: string, line: number, depth: number): OpenNode => {
    const procedure = division === "PROCEDURE" && (kind === "section" || kind === "paragraph");
    const section = kind === "paragraph" && openSection !== null && procedure ? openSection.name : null;
    const node: OpenNode = {
      key: kind === "division" ? `${name} DIVISION` : outlineKey(name, section),
      kind,
      name,
      section,
      depth,
      startLine: line,
      endLine: line,
      procedure,
    };
    nodes.push(node);
    return node;
  };
  const depthBelow = (...parents: (OpenNode | null)[]): number =>
    parents.filter((parent) => parent !== null).length;

  for (let index = 0; index < lines.length; index++) {
    const text = lines[index] ?? "";
    const line = index + 1;
    const [indicatorAt, areaA, areaB, identification] =
      offsetsOf === undefined || ASCII_ONLY.test(text) ? FIXED_OFFSETS : offsetsOf(text);
    const indicator = indicatorAt < 0 ? " " : (text[indicatorAt] ?? " ");
    const contentEnd = identification < 0 ? text.length : identification;
    const blank = areaA < 0 || text.slice(areaA, contentEnd).trim() === "";
    const comment = indicator === "*" || indicator === "/";

    if (comment) {
      if (!previousWasComment) {
        commentRunStart = line;
      }
      previousWasComment = true;
      continue;
    }
    if (previousWasComment && line - 1 > commentRunStart) {
      folds.push({ start: commentRunStart, end: line - 1, comment: true });
    }
    previousWasComment = false;
    if (blank || indicator === "D" || indicator === "d") {
      continue;
    }

    // The words and periods of the line, with the literals and the trailing remark passed over.
    const words: { text: string; at: number }[] = [];
    let from = areaA;
    if (indicator === "-" && literalOpen) {
      // The continued literal reopens at the first quote of the continuation line.
      const reopen = text.slice(areaA, contentEnd).search(/['"]/);
      from = reopen < 0 ? contentEnd : areaA + reopen;
    }
    literalOpen = false;
    const body = contentEnd < text.length ? text.slice(0, contentEnd) : text;
    TOKEN.lastIndex = from;
    for (let match = TOKEN.exec(body); match !== null; match = TOKEN.exec(body)) {
      const token = match[0];
      const first = token[0] ?? "";
      if (first === "'" || first === '"') {
        literalOpen = token.length < 2 || !token.endsWith(first);
      } else if (first === "*") {
        break;
      } else {
        words.push({ text: token.toUpperCase(), at: match.index });
      }
    }
    if (words.length === 0) {
      lastCode = line;
      continue;
    }

    // ---- headers: the first word starts in area A
    let consumed = 0;
    const head = words[0] as { text: string; at: number };
    const second = words[1]?.text ?? "";
    const inAreaA = indicator !== "-" && !inExec && head.at < (areaB < 0 ? text.length : areaB);
    if (headerOpen) {
      const period = words.findIndex((word) => word.text === ".");
      headerOpen = period < 0;
      consumed = period < 0 ? words.length : period + 1;
    } else if (inAreaA) {
      if (DIVISION_NAMES.has(head.text) && second === "DIVISION") {
        closeDivision();
        blocks = [];
        division = head.text === "ID" ? "IDENTIFICATION" : head.text;
        openDivision = open("division", division, line, 0);
        if (division === "PROCEDURE") {
          rootSettled = false;
          rootKey = null;
          headerOpen = !words.some((word) => word.text === ".");
        }
        consumed = words.length;
      } else if (head.text === "END" && second === "PROGRAM") {
        closeDivision();
        blocks = [];
        division = "";
        consumed = words.length;
      } else if (head.text === "DECLARATIVES" && second === ".") {
        closeSection();
        blocks = [];
        openDeclaratives = open("declaratives", "DECLARATIVES", line, depthBelow(openDivision));
        consumed = 2;
      } else if (head.text === "END" && second === "DECLARATIVES") {
        closeSection();
        close(openDeclaratives);
        openDeclaratives = null;
        blocks = [];
        rootSettled = false;
        rootKey = null;
        consumed = words.length;
      } else if (
        second === "SECTION" &&
        head.text !== "." &&
        // A name made of digits alone is a section's only in the procedure division.
        (division === "PROCEDURE" || !/^\d+$/.test(head.text))
      ) {
        closeSection();
        blocks = [];
        openSection = open("section", head.text, line, depthBelow(openDivision, openDeclaratives));
        const period = words.findIndex((word) => word.text === ".");
        consumed = period < 0 ? words.length : period + 1;
      } else if (
        division === "PROCEDURE" &&
        second === "." &&
        !RESERVED_WORDS.has(head.text) &&
        !NEVER_A_NAME.has(head.text)
      ) {
        closeParagraph();
        blocks = [];
        openParagraph = open(
          "paragraph",
          head.text,
          line,
          depthBelow(openDivision, openDeclaratives, openSection),
        );
        consumed = 2;
      } else if (division === "DATA" && /^(?:FD|SD|RD|0?1)$/.test(head.text)) {
        closeDataEntry();
        dataEntryStart = line;
      }
      const opened = nodes[nodes.length - 1];
      if (consumed > 0 && opened !== undefined && opened.startLine === line && opened.procedure) {
        if (!rootSettled && openDeclaratives === null) {
          rootKey = opened.key;
          rootSettled = true;
        }
      }
    }
    if (consumed === 0 && division === "PROCEDURE" && !rootSettled && openDeclaratives === null) {
      // Statements ahead of the first paragraph: execution starts at the division itself.
      rootKey = openDivision?.key ?? null;
      rootSettled = true;
    }

    // ---- statements
    if (division === "PROCEDURE") {
      for (let position = consumed; position < words.length; position++) {
        const word = words[position] as { text: string; at: number };
        if (inExec) {
          if (word.text === "END-EXEC") {
            inExec = false;
            closeBlock("EXEC", line, position === 0);
          }
          continue;
        }
        if (word.text === ".") {
          blocks = [];
          perform = null;
          lastCandidate = null;
          qualifying = false;
          naming = null;
          altering = false;
          previousWord = "";
          continue;
        }
        if (perform !== null) {
          perform.words.push(word.text);
          const [after, then] = perform.words;
          if (INLINE_PERFORM.has(after ?? "") || then === "TIMES") {
            blocks.push({ verb: "PERFORM", line: perform.line });
            perform = null;
          } else if (perform.words.length >= 2) {
            perform = null;
          }
        }
        if (word.text === "PERFORM") {
          perform = { line, words: [] };
        } else if (word.text === "EXEC") {
          blocks.push({ verb: "EXEC", line });
          inExec = true;
        } else if (BLOCK_VERBS.has(word.text)) {
          blocks.push({ verb: word.text, line });
        } else if (word.text.startsWith("END-")) {
          closeBlock(word.text.slice(4), line, position === 0);
        }

        // A word is a reference only where a statement names a procedure: after PERFORM, THRU,
        // GO TO, ALTER, PROCEED TO and INPUT or OUTPUT PROCEDURE, and as the section qualifying one.
        // A data item that shares a paragraph's name is thereby left as the data item it is.
        // The word before, on this line or the one above: a statement may break between GO and TO.
        const previous = previousWord;
        previousWord = word.text;
        if ((word.text === "OF" || word.text === "IN") && lastCandidate !== null) {
          qualifying = true;
        } else if (
          !RESERVED_WORDS.has(word.text) &&
          // Digits alone name a procedure only where a statement names one (PERFORM 0100 THRU 0200).
          (!/^\d+$/.test(word.text) || naming !== null || qualifying)
        ) {
          if (naming === null && !qualifying) {
            lastCandidate = null;
            continue;
          }
          const candidate: Candidate = {
            line,
            start: word.at,
            name: word.text,
            section: openSection?.name ?? null,
            qualifier: null,
          };
          if (qualifying && lastCandidate !== null) {
            lastCandidate.qualifier = word.text;
          }
          candidates.push(candidate);
          lastCandidate = candidate;
          qualifying = false;
          // GO TO takes a list of names before DEPENDING ON; the others take one.
          naming = naming === "list" ? "list" : null;
        } else {
          const named = lastCandidate;
          lastCandidate = null;
          qualifying = false;
          // PERFORM n TIMES: the name before TIMES is the count's data item.
          if (word.text === "TIMES" && named !== null && candidates[candidates.length - 1] === named) {
            candidates.pop();
          }
          if (word.text === "ALTER") {
            // ALTER p1 TO [PROCEED TO] p2, any number of times: every name in it is a procedure's.
            altering = true;
            naming = "list";
          } else if (altering && (word.text === "TO" || word.text === "PROCEED")) {
            naming = "list";
          } else if (word.text !== "IS") {
            altering = false;
            naming =
              word.text === "PERFORM" ||
              // THRU names a procedure where it follows one; between two data items it is a range.
              (THRU_WORDS.has(word.text) && named !== null) ||
              (word.text === "TO" && previous === "PROCEED")
                ? "one"
                : word.text === "GO" || (word.text === "TO" && previous === "GO")
                  ? "list"
                  : word.text === "PROCEDURE" && (previous === "INPUT" || previous === "OUTPUT")
                    ? "one"
                    : null;
          }
        }
      }
    }
    lastCode = line;
  }
  if (previousWasComment && lines.length > commentRunStart) {
    folds.push({ start: commentRunStart, end: lines.length, comment: true });
  }
  closeDivision();

  /** Closes the nearest open block of the verb; the blocks opened inside it are let go. */
  function closeBlock(verb: string, line: number, firstOnLine: boolean): void {
    for (let depth = blocks.length - 1; depth >= 0; depth--) {
      const block = blocks[depth] as Block;
      if (block.verb === verb) {
        blocks.length = depth;
        // A terminator that starts its line stays in view under the folded block.
        const end = firstOnLine ? line - 1 : line;
        if (end > block.line) {
          folds.push({ start: block.line, end, comment: false });
        }
        return;
      }
    }
  }

  const { byKey, refs } = outlineRefs(nodes, candidates);
  return { nodes, folds, refs, byKey, defaultRoot: rootKey };
}

/** The key of the section or paragraph named at a position of the text, or null. */
export function resolveAt(outline: CobolOutline, line: number, column: number): string | null {
  const ref = outline.refs.find(
    (each) => each.line === line && column >= each.startColumn && column <= each.endColumn,
  );
  return ref?.key ?? null;
}
