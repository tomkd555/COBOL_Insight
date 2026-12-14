/**
 * The single renderer/main IPC contract: types and channel names shared by the preload, main and
 * renderer builds.
 *
 * Everything the renderer can reach lives here. The engine CLI is spawned as a child process and its
 * artefacts are read from files; there is no network, no socket and no main-to-renderer push
 * channel. Every exchange is one renderer-initiated `invoke` round trip.
 */

import type { AppSettings } from "./settings";
import type { RulesFile } from "./rulesFile";
import type { RulesRequest, EngineInvocation, EngineResult } from "./ipcEngine";
import type {
  SourceStamp,
  DecodeResult,
  DecodeSourceRequest,
  SaveResult,
  SaveSourceRequest,
} from "./ipcSource";
import type { RuleCatalog, RulesValidation } from "./ipcRules";
import type {
  AssetInventoryItem,
  SarifFinding,
  GraphData,
  ProgramFlow,
  CopyExpansionData,
  FixDiff,
  FixDiffRequest,
  TranspileRequest,
  TranspileArtifacts,
  ReportArtifactRequest,
} from "./ipcArtifacts";
import type {
  EngineOutputPaths,
  ImportSourceRequest,
  ImportSourceResult,
  SaveAsRequest,
  StatRequest,
} from "./ipcFiles";

export type {
  EngineSubcommand,
  EngineCommonOptions,
  ScanRequest,
  LintRequest,
  ReportRequest,
  TranslateRequest,
  FixRequest,
  RulesRequest,
  SaveRequest,
  DecodeRequest,
  EngineInvocation,
  EngineOutputs,
  EngineResult,
} from "./ipcEngine";
export type {
  DecodedLine,
  SourceStamp,
  DecodeResult,
  DecodeSourceRequest,
  SaveReparseError,
  SaveResult,
  SaveSourceRequest,
} from "./ipcSource";
export type { RuleCatalogEntry, RuleCatalog, RulesValidation } from "./ipcRules";
export type {
  AssetInventoryItem,
  SarifFinding,
  RelatedLocation,
  GraphNode,
  GraphEdge,
  GraphParagraph,
  GraphParagraphEdge,
  GraphData,
  FlowParagraph,
  FlowEdge,
  ProgramFlow,
  CopyExpansionLine,
  CopyExpansion,
  CopyExpansionProgram,
  CopyExpansionData,
  FixDiff,
  FixDiffRequest,
  TranspileLanguage,
  TranspileGeneratedFile,
  LineMapEntry,
  TranspileRequest,
  TranspileArtifacts,
  ReportArtifactRequest,
} from "./ipcArtifacts";
export type {
  EngineOutputPaths,
  ImportSourceRequest,
  ImportSourceResult,
  SaveAsRequest,
  StatRequest,
} from "./ipcFiles";

/* ------------------------------------------------------------------ the exposed API */

/** The API contextBridge publishes to the renderer as window.cobolInsight. */
export interface CobolInsightApi {
  /** Runs one engine subcommand. */
  run(invocation: EngineInvocation): Promise<EngineResult>;
  /** Kills the running engine. Does nothing when none is running. */
  cancel(): Promise<void>;
  /** Decodes one source file inside an allowed base directory. */
  decode(request: DecodeSourceRequest): Promise<DecodeResult>;
  /** Writes edited text back over an original, keeping its codepage. */
  save(request: SaveSourceRequest): Promise<SaveResult>;
  /** Lists the built-in and user-defined rules the engine knows about. */
  rules(request: RulesRequest): Promise<RuleCatalog>;
  /** Checks candidate rule-file text without committing it. */
  validateRules(raw: string): Promise<RulesValidation>;

  /** The assets of one asset folder. A project file can hold several, so the root selects one. */
  readInventory(dbPath: string, root: string): Promise<AssetInventoryItem[]>;
  readSarif(path: string): Promise<SarifFinding[]>;
  /** The call graph of one asset folder, selected by the same root as the inventory. */
  readGraph(dbPath: string, root: string): Promise<GraphData>;
  /** The paragraphs and flows of one program, named by its path relative to the asset folder. */
  readProgramFlow(dbPath: string, root: string, relPath: string): Promise<ProgramFlow>;
  readCopyExpansion(path: string): Promise<CopyExpansionData>;
  readFixDiff(request: FixDiffRequest): Promise<FixDiff>;
  readTranspile(request: TranspileRequest): Promise<TranspileArtifacts>;
  readReport(request: ReportArtifactRequest): Promise<string>;

  outputPaths(): Promise<EngineOutputPaths>;
  selectFolder(): Promise<string | null>;
  dirExists(path: string): Promise<boolean>;
  stat(request: StatRequest): Promise<SourceStamp | null>;
  importSource(request: ImportSourceRequest): Promise<ImportSourceResult>;
  /** Writes a copy of generated text where the save dialog points. Null when it was cancelled. */
  saveAs(request: SaveAsRequest): Promise<string | null>;

  readSettings(): Promise<AppSettings>;
  /** Merges shallowly into the stored settings, so a caller need only send the keys it owns. */
  writeSettings(settings: Partial<AppSettings>): Promise<void>;
  readRules(path: string): Promise<RulesFile>;
  writeRules(path: string, file: RulesFile): Promise<void>;
}

/** IPC channel names. The preload invokes them and main handles them; nothing else names a channel. */
export const CHANNELS = {
  engineRun: "engine:run",
  engineCancel: "engine:cancel",
  engineDecode: "engine:decode",
  engineSave: "engine:save",
  engineRules: "engine:rules",
  engineValidateRules: "engine:validate-rules",

  artifactInventory: "artifact:inventory",
  artifactSarif: "artifact:sarif",
  artifactGraph: "artifact:graph",
  artifactProgramFlow: "artifact:program-flow",
  artifactCopyExpansion: "artifact:copy-expansion",
  artifactFixDiff: "artifact:fix-diff",
  artifactTranspile: "artifact:transpile",
  artifactReport: "artifact:report",

  fsOutputPaths: "fs:output-paths",
  fsSelectFolder: "fs:select-folder",
  fsDirExists: "fs:dir-exists",
  fsStat: "fs:stat",
  fsImportSource: "fs:import-source",
  fsSaveAs: "fs:save-as",

  settingsRead: "settings:read",
  settingsWrite: "settings:write",
  rulesRead: "rules:read",
  rulesWrite: "rules:write",
} as const;

/**
 * The file name scan writes the COPY expansion table under. Main names it in the engine arguments
 * and the renderer reads it from the same place, so both must agree on this one constant.
 */
export const COPY_EXPANSION_FILE_NAME = "cobol-insight-copy-expansion.json";
