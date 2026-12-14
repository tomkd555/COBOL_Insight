/** The artefacts the renderer reads: inventory, findings, call graph, COPY expansion, fix diffs, transpile output and reports. */

/* ------------------------------------------------------------------ artefacts */

/** One row of the asset inventory (SOURCE joined with NODE.type and the scan finding count). */
export interface AssetInventoryItem {
  id: number;
  /** Path relative to the asset folder, e.g. cobol/SYK001.cbl. */
  path: string;
  /** The last segment of `path`. */
  name: string;
  /** NODE.type (PROGRAM/JCL/COPYBOOK/BMS/SQL). UNKNOWN when no node was registered. */
  type: string;
  /** SOURCE.codepage; null when decoding failed. */
  codepage: string | null;
  findingCount: number;
}

/** One SARIF 2.1.0 result flattened into what the screens need. */
export interface SarifFinding {
  ruleId: string;
  /** SARIF level (error/warning/note/none). */
  level: string;
  message: string;
  /** Path relative to the asset folder. */
  file: string;
  startLine: number;
  startColumn: number;
  /** The places the finding is about besides its own line (SARIF codeFlows, flattened). */
  related?: RelatedLocation[];
}

/** One step of a finding's code flow: a position with the engine's label for it. */
export interface RelatedLocation {
  file: string;
  line: number;
  label: string;
}

/** One node of the call graph (NODE table). */
export interface GraphNode {
  id: number;
  /**
   * NODE.type (JOB/STEP/PROGRAM/JCL/COPYBOOK/BMS/DATASET/DB2_TABLE/IMS_PSB/IMS_DATABASE/MQ_QUEUE and
   * so on). The row of a JCL file that holds a job is read as JOB, and the row of an Easytrieve
   * program the graph links as PROGRAM (see readGraph).
   */
  type: string;
  label: string;
}

/** One call-graph edge (CALL_EDGE table). */
export interface GraphEdge {
  from: number;
  to: number;
  /** EdgeKind (CALL/EXECUTION/REFERENCE/TRANSACTION_TRANSITION/MAP_REFERENCE). */
  kind: string;
  /** Resolution (CONSTANT/DATAFLOW/UNRESOLVED); null when not recorded. */
  resolution: string | null;
  /** Execution order among the edges leaving one node (1-based). 0 when no order applies. */
  seq: number;
  /** The calling line, when known. */
  line: number | null;
  /**
   * How the origin uses the target: READ/WRITE/UPDATE/CREATE/DELETE/UNKNOWN for a step and a data
   * set, the letters R, C, U and D for a program and a Db2 table. Null when the engine recorded
   * none.
   */
  access: string | null;
}

/** One paragraph of one program (PARAGRAPH joined to the asset through PROGRAM). */
export interface GraphParagraph {
  id: number;
  programSourceId: number;
  name: string;
  startLine: number;
  endLine: number;
}

/** One paragraph-to-paragraph flow (PARAGRAPH_EDGE table). */
export interface GraphParagraphEdge {
  programSourceId: number;
  from: number;
  /** Resolved target PARAGRAPH.id, or null when only the name is known. */
  to: number | null;
  toName: string;
  /** PERFORM (returns), GOTO (does not return) or FALLTHROUGH (flows into the next paragraph). */
  kind: string;
  line: number | null;
  seq: number;
}

/** Everything the call-graph view needs: the inter-program layer and the paragraph layer. */
export interface GraphData {
  nodes: GraphNode[];
  edges: GraphEdge[];
  paragraphs: GraphParagraph[];
  paragraphEdges: GraphParagraphEdge[];
}

/** One section or paragraph of the program under view (PARAGRAPH table). */
export interface FlowParagraph {
  id: number;
  name: string;
  /** SECTION or PARAGRAPH. */
  kind: string;
  /** The section a paragraph belongs to; null for a section and for a paragraph outside any. */
  sectionName: string | null;
  startLine: number;
  endLine: number;
}

/** One flow leaving a paragraph of the program under view (PARAGRAPH_EDGE table). */
export interface FlowEdge {
  from: number;
  /** Resolved target PARAGRAPH.id; null for a call of another program and for an unknown name. */
  to: number | null;
  /** The paragraph name, or the program name for CALL and XCTL (a data name where the call is dynamic). */
  toName: string;
  /** PERFORM, GOTO, FALLTHROUGH, CALL (CALL and CICS LINK: returns) or XCTL (does not return). */
  kind: string;
  /** The end of a PERFORM … THRU range; null when there is none or its name is unknown. */
  thru: number | null;
  thruName: string | null;
  line: number | null;
  /** Order among the flows leaving one paragraph (1-based). */
  seq: number;
  /** For CALL and XCTL, the asset holding the called program; null when no asset declares it. */
  toPath: string | null;
}

/** The paragraphs of one program in definition order, and the flows between them. */
export interface ProgramFlow {
  paragraphs: FlowParagraph[];
  edges: FlowEdge[];
}

/** One expanded line of a COPY statement. */
export interface CopyExpansionLine {
  /** Line number inside the copybook (1-based). */
  copybookLine: number;
  /** Text after REPLACING; comment lines, the sequence area and the identification area are blank. */
  text: string;
  /**
   * The copybook the line comes from where a nested COPY brought it in, written as the expansion's
   * own path is; null for a line of the expansion's own copybook. `copybookLine` counts in it.
   */
  copybookPath: string | null;
}

/**
 * One COPY statement expanded inline, with the lines its nested COPY statements bring in. Code the
 * parser inserts itself (SQLCA, say) stays outside the expansion.
 */
export interface CopyExpansion {
  copyStatementLine: number;
  copybookName: string;
  /** Relative to the asset folder; absolute for copybooks outside it. */
  copybookPath: string;
  lines: CopyExpansionLine[];
}

/** One program's expansions. Programs with no COPY statement do not appear. */
export interface CopyExpansionProgram {
  path: string;
  programId: string;
  expansions: CopyExpansion[];
}

/** The COPY expansion table scan writes. Programs are sorted by relative path. */
export interface CopyExpansionData {
  programs: CopyExpansionProgram[];
}

/** The original and fixed text of one file, ready for a diff view. */
export interface FixDiff {
  relPath: string;
  originalText: string;
  fixedText: string;
}

/** Which original and fixed files to pair up. */
export interface FixDiffRequest {
  originalPath: string;
  fixedPath: string;
  relPath: string;
}

/** The transpile target language, derived from the generated file's extension. */
export type TranspileLanguage = "python" | "java";

/** One file translate wrote, flat under its output directory. */
export interface TranspileGeneratedFile {
  name: string;
  language: TranspileLanguage;
  text: string;
}

/** One LINE_MAP row. Ranges are 1-based and inclusive. */
export interface LineMapEntry {
  cobolLineStart: number;
  cobolLineEnd: number;
  genFile: string;
  genLineStart: number;
  genLineEnd: number;
}

/** Which translate artefacts to read. */
export interface TranspileRequest {
  /** The translate --out directory; the runner writes generated files flat under it. */
  outDir: string;
  /** The SQLite project file holding LINE_MAP. */
  dbPath: string;
  /** The COBOL source whose translation to read (SOURCE.path form, e.g. cobol/SYK001.cbl). */
  cobolRelPath: string;
}

/** Generated files plus the line correspondence table. */
export interface TranspileArtifacts {
  files: TranspileGeneratedFile[];
  lineMap: LineMapEntry[];
}

/** Which report artefact to read and in which form. */
export interface ReportArtifactRequest {
  path: string;
  kind: "html" | "text";
}
