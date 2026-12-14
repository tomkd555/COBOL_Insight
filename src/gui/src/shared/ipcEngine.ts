/** The engine subcommands the GUI launches, their requests and what a run returns. */

/* ------------------------------------------------------------------ engine invocation */

/** The engine subcommands the GUI can launch. */
export type EngineSubcommand =
  | "scan"
  | "lint"
  | "report"
  | "translate"
  | "fix"
  | "rules"
  | "save"
  | "decode";

/** Options every asset-folder command shares. */
export interface EngineCommonOptions {
  /** The asset folder (picocli positional argument INPUT_DIR). */
  inputDir: string;
  /** Copybook search paths (repeated --copybook-path). */
  copybookPaths?: string[];
  /** Per-file codepage overrides (--codepage FILE=CHARSET). Keys are relative paths or file names. */
  codepageOverrides?: Record<string, string>;
  /**
   * The one rule configuration file (--rules). It carries both the enable/disable state of the
   * built-in rules and the user-defined rules; V1's separate --rule-config and --user-rules are
   * gone.
   */
  rulesFile?: string;
}

export interface ScanRequest extends EngineCommonOptions {
  /** The SQLite project file (--db). */
  db?: string;
  /** Where to write the COPY expansion table (--copy-expansion). */
  copyExpansion?: string;
}

export interface LintRequest extends EngineCommonOptions {
  /** SARIF 2.1.0 output file for the lint findings (--sarif). */
  sarifFile?: string;
  /** SARIF 2.1.0 output file for the SQL findings (--sql-sarif). */
  sqlSarifFile?: string;
  /**
   * What to analyse inside the asset folder (repeated --scope), each a path relative to inputDir
   * naming a file or a directory. The folder stays the root, so the relative paths in the SARIF are
   * the same as in a whole-folder run. Absent means the whole folder. lint alone accepts this.
   */
  scope?: string[];
}

/** report reads existing artefacts; it takes no asset folder and no parsing options. */
export interface ReportRequest {
  db?: string;
  sarifFile?: string;
  sqlSarifFile?: string;
  htmlFile?: string;
  textFile?: string;
}

export interface TranslateRequest extends EngineCommonOptions {
  db?: string;
  language?: "python" | "java" | "both";
  outDir?: string;
}

export interface FixRequest extends EngineCommonOptions {
  outDir?: string;
}

/** The only subcommand that takes no asset folder. */
export interface RulesRequest {
  /** The rule configuration file whose contents shape `enabled` and add the user-defined rules. */
  rulesFile?: string;
}

/**
 * Writes the edited text back over the original. The edited text is handed over as a UTF-8 file
 * because Node cannot encode Shift_JIS or EBCDIC; the engine re-encodes to the original codepage.
 */
export interface SaveRequest {
  /** Absolute path of the original to overwrite (--file). */
  file: string;
  /** UTF-8 file holding the full edited text (--edited). */
  editedFile: string;
  /** Manual codepage for the original (--codepage). */
  codepage?: string;
  // aislop-ignore-next-line ai-slop/narrative-comment -- names the engine option the field maps to
  copybookPaths?: string[];
  /** The project file the recorded codepage is read from (--db). */
  db?: string;
}

/**
 * Decodes one source file to text plus its per-line byte geometry. The engine owns every codepage
 * (Shift_JIS, UTF-8, EBCDIC CP930/CP939); the renderer never sees bytes.
 */
export interface DecodeRequest {
  /** Absolute path of the file to decode (--file). */
  file: string;
  /** Manual codepage (--codepage). Omitted means "let the engine detect it". */
  codepage?: string;
  /** The project file holding the codepage recorded at scan time (--db). */
  db?: string;
  /** Where the engine writes the decode result JSON (--out). */
  outFile: string;
}

/** Subcommand paired with its typed request. This union is the input to argv assembly. */
export type EngineInvocation =
  | { subcommand: "scan"; request: ScanRequest }
  | { subcommand: "lint"; request: LintRequest }
  | { subcommand: "report"; request: ReportRequest }
  | { subcommand: "translate"; request: TranslateRequest }
  | { subcommand: "fix"; request: FixRequest }
  | { subcommand: "rules"; request: RulesRequest }
  | { subcommand: "save"; request: SaveRequest }
  | { subcommand: "decode"; request: DecodeRequest };

/** Resolved paths of the artefacts an invocation wrote. The renderer reads artefacts from here. */
export interface EngineOutputs {
  db?: string;
  sarif?: string;
  sqlSarif?: string;
  html?: string;
  text?: string;
  outDir?: string;
  copyExpansion?: string;
}

/** The outcome of one child-process run. */
export interface EngineResult {
  subcommand: EngineSubcommand;
  /**
   * The engine encodes finding severity in its exit code (0 = clean, 1 = warnings, 2 = errors), so a
   * run that ends with 1 or 2 has still completed. -1 means the process was killed and reported no code.
   */
  exitCode: number;
  /** The trailing summary JSON line of stdout, or null when there is none. */
  summary: Record<string, unknown> | null;
  stdout: string;
  stderr: string;
  outputs: EngineOutputs;
}
