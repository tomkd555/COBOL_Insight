/** The shapes the screen reader works with: segments, rows, screens and the lines they merge into. */

export type ScreenKind = "ispf-edit" | "ispf-browse" | "seu" | "plain";

export interface ScreenPaste {
  readonly kind: ScreenKind;
  /** The source lines, each starting at column 1 of the record. Empty when the kind is plain. */
  readonly lines: readonly string[];
  /** The record column the first screen's data window starts at. */
  readonly firstColumn: number;
  readonly removed: {
    /** Rows the panel draws around the source. */
    readonly chrome: number;
    /** Lines a later screen repeated with the same text. */
    readonly duplicates: number;
  };
  /** Lines a later screen repeated with different text. The later text is the one kept. */
  readonly conflicts: number;
  /** Screen rows whose number field held a flag, a label or a line command; a line shown that way on two screens counts twice. */
  readonly unnumbered: number;
  /** Lines the edit panel had excluded from display and no pasted screen shows: what the copy lacks. */
  readonly hidden: number;
  /** The panel kinds the screens were read as, in the order they first appear; each kind's lines form one block. */
  readonly kinds: readonly PanelKind[];
}

export type PanelKind = Exclude<ScreenKind, "plain">;

export interface Segment {
  readonly kind: PanelKind;
  /**
   * Whether a title row gave the extent of its data window: its own, or that of another screen of
   * its kind. A segment without one takes its geometry from the text.
   */
  readonly titled: boolean;
  /** The record column of the first cell of the data window. */
  readonly first: number;
  /** The width of the data window in cells. */
  readonly width: number;
  /** Browse only: the line number of the first row of the data area, or null when unknown. */
  readonly topLine: number | null;
  readonly rows: string[];
}

/** One row of a screen that holds a source line. */
export interface Row {
  readonly kind: "row";
  /** The line's number, which identifies the same line on two screens; null where the field held none. */
  readonly key: string | null;
  /** The number field showed the key, whole or as what a line command left of it; an inferred key was shown by none. */
  readonly shown: boolean;
  /** The line as the row shows it, from column 1 of the record. */
  readonly text: string;
  /**
   * The record columns the row covers: its window, and the sequence area too where the number field
   * of a window that starts at the indicator shows the row's number.
   */
  readonly from: number;
  readonly to: number;
  /** The editor marks the row as a line just inserted, which no earlier screen can have numbered. */
  readonly inserted: boolean;
  /**
   * The number field holds a mark that leaves the text as it was — a label, an error flag or a line
   * command — so the row can repeat a numbered line by its text.
   */
  readonly kept: boolean;
  /**
   * Set where the number is a guess from the row's place at the edge of its screen: the row as it
   * reads where the line of that number shows other text.
   */
  readonly withoutNumber?: Row;
}

/** Lines the panel left out of the display at this place. */
export interface Skip {
  readonly kind: "skip";
  readonly count: number;
  /** The numbers of the lines left out, where a regular numbering and a numbered row beside the place give them. */
  readonly numbers: readonly number[] | null;
}

export type Item = Row | Skip;

/** The rows of one screen, in the order the screen shows them. */
export interface Screen {
  readonly kind: PanelKind;
  readonly items: Item[];
  /** The window starts at the indicator and the number field shows the sequence area. */
  readonly fill: boolean;
}

/** One source line as the screens read so far give it. */
export interface Line {
  key: string | null;
  /** A screen showed the key in its number field. */
  shown: boolean;
  text: string;
  /** The record columns the screens so far covered. */
  from: number;
  to: number;
  /** The key is a guess from the place of a row at the edge of a screen; a row of that number with other text takes it. */
  tentative: boolean;
  /** The line came from a row the editor marked as just inserted and has no number yet. */
  inserted: boolean;
}

/** A place where a screen left lines out, between the two lines its neighbouring rows became. */
export interface Hole {
  readonly before: Line | null;
  readonly after: Line | null;
  readonly count: number;
  readonly kind: PanelKind;
  readonly numbers: readonly number[] | null;
}

export interface Merged {
  duplicates: number;
  conflicts: number;
  readonly holes: Hole[];
}

export interface Tally {
  chrome: number;
  unnumbered: number;
}
