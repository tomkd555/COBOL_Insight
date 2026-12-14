/** Decoding a source file for the editor and saving edited text back over it. */

/* ------------------------------------------------------------------ decode */

/** Byte geometry of one decoded line: its byte length and the character offsets of the COBOL areas. */
export interface DecodedLine {
  /**
   * Length of the line in the original encoding, its line terminator included — one byte for LF, two
   * for CRLF. EBCDIC shift-out and shift-in bytes count too, since they occupy byte columns. The last
   * line of the file runs to the end of the file.
   */
  byteLength: number;
  /**
   * Character offsets of the fixed-format column boundaries, as [indicator, area A, area B,
   * identification] — that is, the zero-based character index within the line at which byte columns
   * 7, 8, 12 and 73 begin, or -1 when the line does not reach the column.
   *
   * A column landing inside a double-byte character does not split it: the boundary is the first
   * character starting at or after that byte. The line terminator is one of the characters searched,
   * so an exactly 72-byte line reports the position just past its text for column 73;
   * only a final line that ends without a terminator reports -1 there. The columns are counted in the
   * original encoding's bytes and the answer is a UTF-16 offset into the decoded text, so the two
   * coincide only on a line of single-byte characters.
   */
  boundaries: [number, number, number, number];
}

/** Timestamp and size of the file at the moment it was decoded, for stale-edit detection. */
export interface SourceStamp {
  mtimeMs: number;
  byteSize: number;
}

export interface DecodeResult {
  text: string;
  /** The codepage actually used. */
  codepage: string;
  /** Whether the codepage came from detection; false when the request named it. */
  detected: boolean;
  lines: DecodedLine[];
  stamp: SourceStamp;
  /** Non-empty when the file could not be decoded; `text` is then empty. */
  error: string;
}

/** Request to decode one file inside an allowed base directory. */
export interface DecodeSourceRequest {
  /** Boundary for the path check: the asset folder, or one of the copybook search paths. */
  baseDir: string;
  /** The file to decode, relative to baseDir or absolute inside it. */
  path: string;
  codepage?: string;
  /** The project file holding the codepage recorded at scan time. */
  db?: string;
}

/* ------------------------------------------------------------------ save */

/** One error reported by the reparse verification. */
export interface SaveReparseError {
  line: number;
  message: string;
}

/**
 * The save summary.
 *
 * exitCode 0 means written, or, with `written` false, that the disk already held the text; 1 means
 * written but the reparse found problems (the write is not rolled back); 2 means refused, or written
 * with a failed reparse check, and `written` says which. Copybooks, JCL and BMS cannot be parsed on
 * their own and therefore always report 1.
 */
export interface SaveResult {
  written: boolean;
  /** Absolute path of the original that was written (separators normalised to /). */
  path: string;
  reparseErrors: SaveReparseError[];
  /** Why the write was refused, or why the reparse check after a write failed. Empty otherwise. */
  error: string;
  exitCode: number;
  /**
   * True when the original no longer carried the request's `expectedStamp` once the save's turn came:
   * nothing was written, and the screen asks the user what to do with the draft.
   */
  stale?: boolean;
}

/** Request to write edited text back over an original inside an allowed base directory. */
export interface SaveSourceRequest {
  baseDir: string;
  path: string;
  /** The full edited text. LF line endings are fine; the engine matches the original's style. */
  editedText: string;
  codepage?: string;
  copybookPaths?: string[];
  /**
   * The stamp the editor holds for the original. Main compares it with the file's stamp once the
   * save's turn has come and writes only while the two agree. Absent when the user chose to overwrite
   * or when the editor holds no known stamp.
   */
  expectedStamp?: SourceStamp;
}
