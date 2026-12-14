/** Filesystem requests: output paths, importing text as a source file, save-as copies and stat. */

/* ------------------------------------------------------------------ filesystem */

/**
 * Where the engine writes its artefacts. Main derives these from userData (the portable `data/`
 * directory in a distribution) and the renderer passes them straight back as engine arguments.
 * Relying on the engine's defaults plus a matching working directory would let the write location
 * and the read location drift apart.
 */
export interface EngineOutputPaths {
  readonly db: string;
  readonly sarif: string;
  /** Kept apart from `sarif`: lint writes both files in one run and must not have one overwrite the other. */
  readonly sqlSarif: string;
  /**
   * Where a scoped lint writes, leaving `sarif` and `sqlSarif` as they are. A scoped run reports only the
   * assets its scope covers, so letting it write the whole-folder pair would leave the report —
   * which is generated from those two files — covering one asset while naming the whole folder.
   */
  readonly scopedSarif: string;
  readonly scopedSqlSarif: string;
  readonly copyExpansion: string;
  /** The rule configuration file, written by the GUI and read by the engine. */
  readonly rules: string;
}

/** Text copied out of a terminal emulator, to be written into the asset folder as a source file. */
export interface ImportSourceRequest {
  inputDir: string;
  /** Destination folder as a path relative to the asset folder; "" means the asset folder itself. */
  destDir: string;
  /** File name as typed; the blanks around it are dropped. */
  fileName: string;
  lines: string[];
  overwrite: boolean;
}

/** The import outcome. "exists" means a file of that name is there and overwriting was not allowed. */
export interface ImportSourceResult {
  status: "written" | "exists";
  relPath: string;
  /** 0 when status is "exists". */
  lineCount: number;
}

/** A copy of a generated artefact, written wherever the save dialog points. */
export interface SaveAsRequest {
  /** The file name the dialog offers. */
  fileName: string;
  /** The text to write. It is written as UTF-8. */
  text: string;
}

/** Which file to stat, inside an allowed base directory. */
export interface StatRequest {
  baseDir: string;
  path: string;
}
