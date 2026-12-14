/** The words and patterns the COBOL outline scanner reads a line with. */

import { FIXED_OFFSETS, SEQUENCE_COLUMNS } from "./columns";

/**
 * A division header in fixed format: the sequence area, a blank indicator, then a word that starts
 * in area A, followed by DIVISION.
 */
export const DIVISION_HEADER = new RegExp(
  `^.{${SEQUENCE_COLUMNS}}[ ]\\s{0,${FIXED_OFFSETS[2] - FIXED_OFFSETS[1] - 1}}\\S+\\s+DIVISION\\b`,
  "i",
);

/** Words that end a sentence's first word without naming a paragraph, beyond what the grammar reserves. */
export const NEVER_A_NAME = new Set(["EJECT", "SKIP1", "SKIP2", "SKIP3", "TITLE", "RUN", "USE", "ID"]);

export const DIVISION_NAMES = new Set(["IDENTIFICATION", "ID", "ENVIRONMENT", "DATA", "PROCEDURE"]);

/** Verbs whose statement an END- terminator can close. */
export const BLOCK_VERBS = new Set([
  "IF", "EVALUATE", "READ", "WRITE", "REWRITE", "DELETE", "START", "RETURN", "SEARCH", "CALL",
  "COMPUTE", "ADD", "SUBTRACT", "MULTIPLY", "DIVIDE", "STRING", "UNSTRING", "INVOKE", "XML", "JSON",
  "EXEC",
]);

/** The words that follow PERFORM where its statements are written in line. */
export const INLINE_PERFORM = new Set(["UNTIL", "VARYING", "WITH", "TEST"]);
/** The two spellings of the word that names the end of a PERFORM range. */
export const THRU_WORDS = new Set(["THRU", "THROUGH"]);

// Same word characters as the grammar (vendor/monarch WORD), with a leading digit allowed: a
// paragraph is commonly named 1000-INIT.
export const WIDE = "\\u00c0-\\u2fff\\u3001-\\uffef";
export const TOKEN = new RegExp(
  `'(?:[^']|'')*'?|"(?:[^"]|"")*"?|\\*>.*|[A-Za-z0-9${WIDE}][A-Za-z0-9${WIDE}-]*|\\.(?=\\s|$)`,
  "g",
);

// Only a line holding a character outside ASCII needs its offsets worked out.
// eslint-disable-next-line no-control-regex
export const ASCII_ONLY = /^[\x00-\x7f]*$/;
