/** The columns and the patterns of the rows a terminal emulator screen draws around the source. */

import { AREA_COLUMNS, SEQUENCE_COLUMNS } from "./columns";

/** The record column of the indicator: a window the editor moved past the sequence numbers starts there. */
export const INDICATOR_COLUMN = AREA_COLUMNS[0];

/** The last column of area B, where the edit window COBOL numbering gives ends. */
export const STATEMENT_END = AREA_COLUMNS[3] - 1;

/** A width for a window whose extent the copy does not state. */
export const UNBOUNDED = 1000;

/** The share of the filled rows that has to show a shape for the text to be read as that shape. */
export const SHAPE_SHARE = 0.6;

/** Older ISPF releases show the window's columns with three digits. */
export const EDIT_TITLE = /^\s*(?:EDIT|VIEW)\s+\S.*\bColumns\s+(\d{3,5})\s+(\d{3,5})\s*$/i;
export const BROWSE_TITLE = /^\s*BROWSE\s+\S.*\bLine\s+(\d+)\s+Col\s+(\d+)\s+(\d+)\s*$/i;
export const SEU_TITLE = /^\s*Columns\s*[. ]*:\s*(\d+)\s+(\d+)\s+(?:Edit|Browse)\b/i;
/**
 * A title row whose right-hand part holds a short message where the window's extent stands, as after
 * a FIND: the panel's name, then a data set name.
 */
export const MESSAGE_TITLE =
  /^\s*(EDIT|VIEW|BROWSE)\s+[A-Z#$@][\w#$@-]*(?:\.[A-Z#$@][\w#$@-]*)+(?:\([\w#$@+-]+\))?(?:\s|$)/i;

export const COMMAND_ROW = /^\s*(?:Command|Scroll)\s*===>|^\s*SEU==>/i;
/** The format line SEU draws under its command line. */
export const FORMAT_ROW = /^\s*FMT\s/i;
export const KEY_LEGEND = /^\s*P?F\d{1,2}=\S/;
export const ACTION_BAR = /^\s*(?:File|Menu)\s{2,}\S+(?:\s{2,}\S+)+\s*$/;
export const SEPARATOR = /^\s*[-_─━]{10,}\s*$/;
export const BROWSE_MARKER = /^\s*\*{3,}\s*(Top|Bottom) of Data\s*\*{3,}\s*$/i;
/** The column-identification line of a browse display (the COLS command): it stands above the data. */
export const BROWSE_SCALE = /^\s*\d?(?:[-+]+\d){3,}[-+\d]*\s*$/;
/** The marker for lines left out of the display: dashes in the number field, then the count. */
export const HIDDEN_FIELD = /^ *-[ -]*$/;
export const HIDDEN_LINES = /(\d+)\s+Line\(s\) not Displayed/i;

export const EDIT_NUMBER = /^\d{6}$/;
export const SEU_NUMBER = /^\d{4}\.\d{2}$/;
/**
 * An edit line command typed over the number field, still waiting for Enter: the command, perhaps a
 * blank, then digits, which are a count it carries and what is left of the number, then blanks where
 * the field was erased.
 */
export const EDIT_COMMAND =
  /^(?:CC?|MM?|DD?|RR?|I|A|B|OO?|XX?|S|F|L|T[SEFJ]|UCC?|LCC?|MDD?|COLS|BNDS|TABS|MASK|\(\(?|\)\)?|<<?|>>?) *(\d*) *$/i;
/** A label the user gave a line: it takes the place of the number. */
export const EDIT_LABEL = /^\.[A-Za-z][A-Za-z0-9]{0,4} *$/;
/**
 * An SEU line command typed over the sequence field: the command, perhaps blanks, then what is left
 * of the number, or blanks alone where the rest was erased.
 */
export const SEU_COMMAND = /^[A-Za-z]{1,4} *(?:([\d.]{2,}) *)?$/;
/** Number fields the edit panel writes on rows of its own: the scale, messages, notes, profile and bounds rows, the data markers. */
export const PANEL_FIELD = /^(?:==?[A-Z]+[>=]|\*+)$/;
/** Number fields that flag a line of data without numbering it. */
export const EDIT_FLAGS = new Set(["==CHG>", "==ERR>", "''''''", "......"]);
/** The number field of a line the editor has just inserted, in either editor. */
export const INSERTED = /^(?:'+|\.+)$/;
/** A fixed-format record as a window from column 1 shows it: sequence area, indicator, statement. */
export const RECORD_SHAPE = new RegExp(`^[ \\d]{${SEQUENCE_COLUMNS}}[ */\\-D]`);
