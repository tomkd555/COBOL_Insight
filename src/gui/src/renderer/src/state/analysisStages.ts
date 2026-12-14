/** The stages of an analysis: the scan, the lint, and a lint confined to one asset or folder. */

import type { EngineOutputPaths, SarifFinding } from "../../../shared/ipc";
import { api, engineFailure, errorMessage } from "../api";
import { clearCopyExpansionCache } from "../editors/source/copyZones";
import { text } from "../i18n/text";
import type { ArtifactState } from "./projectStore";
import {
  hasStderr,
  readStage,
  type Dispatch,
  type ScanOutcome,
  type StageTools,
} from "./useStageTools";
import type { Notify } from "./useShellStartup";

/**
 * Stage 1, which the whole-folder entry points start with. Null means the run is already over:
 * the output paths could not be resolved, or the scan was cancelled.
 */
export async function scanStage(
  tools: StageTools,
  dispatch: Dispatch,
  inputDir: string,
  keepFindings = false,
): Promise<ScanOutcome | null> {
  const { cancelled, resolvePaths, stage, launch, options, logStderr, stopped, stageFailed } = tools;
  cancelled.current = false;
  dispatch({ type: "SET_INPUT_DIR", inputDir });
  dispatch({ type: "START_RUN", keepFindings });

  const paths = await resolvePaths();
  if (paths === null) {
    return null;
  }

  // The scan stage comes first: its project file is what every later read depends on.
  stage(1, text.run.scan);
  try {
    const finished = await launch({
      subcommand: "scan",
      request: { ...options(inputDir, paths), db: paths.db, copyExpansion: paths.copyExpansion },
    });
    logStderr(finished.stderr);
    // A scan that printed its summary has rewritten the project file, whatever came after: a
    // cancel that arrived as it ended stops the run at the next stage, and the views still get
    // the inventory and, once the scan is recorded (STRUCTURE_SCANNED moves the epoch the source
    // view keys its read on), the fresh COPY expansion of the file as it now is.
    if (finished.summary === null && stopped(text.run.scan)) {
      return null;
    }
    const crashed = engineFailure(finished);
    if (crashed !== null) {
      // The engine died. After a scan the user asked for, the project file still holds the
      // previous run's assets, so the path is cleared and the views reading it stop drawing them.
      // The scan after a write keeps them: they describe the folder as it was before the write,
      // the written assets stay stale, and the views say what is still unread.
      if (!keepFindings) {
        dispatch({ type: "SET_INVENTORY", result: { status: "error", message: crashed }, dbPath: null });
      }
      stageFailed(text.run.scan, hasStderr(finished.stderr) ? undefined : crashed);
      return { paths, failed: true };
    }
    // A finished scan is the only thing that rewrites the COPY expansion table; anything the
    // source view cached from an earlier one is now stale.
    clearCopyExpansionCache();
    const ok = await readStage(
      () => api().readInventory(paths.db, inputDir),
      (result) => {
        // An inventory the scan after a write could not read back leaves the one on screen.
        if (result.status === "ready" || !keepFindings) {
          dispatch({ type: "SET_INVENTORY", result, dbPath: paths.db });
        }
        if (result.status === "ready") {
          dispatch({ type: "LOG", text: text.run.scanDone(result.items.length) });
        } else {
          stageFailed(text.run.scan, result.message);
        }
      },
    );
    return { paths, failed: !ok };
  } catch (error) {
    if (!keepFindings) {
      dispatch({ type: "SET_INVENTORY", result: { status: "error", message: errorMessage(error) }, dbPath: null });
    }
    stageFailed(text.run.scan, errorMessage(error));
    return { paths, failed: true };
  }
}

/**
 * Stage 2: lint. One engine run writes both the code and the SQL findings; a scope confines it to
 * one asset or one folder. Null means a cancel killed it and the run is over; otherwise the answer
 * carries why the stage failed, with a null reason when it finished.
 */
export async function lintStage(
  tools: StageTools,
  dispatch: Dispatch,
  inputDir: string,
  paths: EngineOutputPaths,
  scope?: string,
): Promise<{ reason: string | null } | null> {
  const { stage, launch, options, logStderr, stopped, stageFailed } = tools;
  stage(2, text.run.lint);
  // A scoped run writes a pair of its own: the whole-folder pair is what the report is generated
  // from, and a run over one asset must not leave that file holding one asset's findings.
  const sarifFile = scope === undefined ? paths.sarif : paths.scopedSarif;
  const sqlSarifFile = scope === undefined ? paths.sqlSarif : paths.scopedSqlSarif;
  try {
    const finished = await launch({
      subcommand: "lint",
      request: {
        ...options(inputDir, paths),
        sarifFile,
        sqlSarifFile,
        scope: scope === undefined ? undefined : [scope],
      },
    });
    logStderr(finished.stderr);
    if (stopped(text.run.lint)) {
      return null;
    }
    const crashed = engineFailure(finished);
    if (crashed !== null) {
      const failure: ArtifactState<SarifFinding> = { status: "error", message: crashed };
      dispatch({ type: "SET_FINDINGS", result: failure, scope });
      dispatch({ type: "SET_SQL_FINDINGS", result: failure, scope });
      stageFailed(text.run.lint, hasStderr(finished.stderr) ? undefined : crashed);
      return { reason: crashed };
    }
    let count = 0;
  let reason: string | null = null;
  const readFindings = (
    file: string,
    type: "SET_FINDINGS" | "SET_SQL_FINDINGS",
  ): Promise<boolean> =>
    readStage(
      () => api().readSarif(file),
      (result) => {
        dispatch({ type, result, scope });
        if (result.status === "ready") {
          count += result.items.length;
        } else {
          reason ??= result.message;
          stageFailed(text.run.lint, result.message);
        }
      },
    );
  const lintOk = await readFindings(sarifFile, "SET_FINDINGS");
  const sqlOk = await readFindings(sqlSarifFile, "SET_SQL_FINDINGS");
  if (lintOk && sqlOk) {
      dispatch({ type: "LOG", text: text.run.stageDone(text.run.lint, count) });
    }
    return { reason };
  } catch (error) {
    const failure: ArtifactState<SarifFinding> = {
      status: "error",
      message: errorMessage(error),
    };
    dispatch({ type: "SET_FINDINGS", result: failure, scope });
    dispatch({ type: "SET_SQL_FINDINGS", result: failure, scope });
    stageFailed(text.run.lint, errorMessage(error));
    return { reason: errorMessage(error) };
  }
}

/** What a scoped run calls: the scan of the whole folder, and the lint of the scope. */
export interface ScopeSteps {
  readonly scanFolder: (
    inputDir: string,
    options: { keepFindings: boolean },
  ) => Promise<ScanOutcome | null>;
  readonly runLint: (
    inputDir: string,
    paths: EngineOutputPaths,
    scope?: string,
  ) => Promise<{ reason: string | null } | null>;
}

/** Lints one asset or folder, after a scan where assets were written since the last one. */
export async function scopedRun(
  tools: StageTools,
  steps: ScopeSteps,
  { dispatch, notify, staleNow }: { dispatch: Dispatch; notify: Notify; staleNow: boolean },
  inputDir: string,
  scope: string,
): Promise<void> {
  const { cancelled, abandoned, resolvePaths } = tools;
  const { scanFolder, runLint } = steps;
  cancelled.current = false;
  if (staleNow) {
    // Assets were written that no finished scan has read (the scan after the write failed, was
    // stopped, ran before a later write, or has yet to run), so the project file is brought
    // level first.
    const scanned = await scanFolder(inputDir, { keepFindings: true });
    if (scanned === null || abandoned()) {
      return;
    }
    if (scanned.failed) {
      dispatch({ type: "FINISH_RUN", failed: true });
      return;
    }
  }
  // The findings already on screen stay: this run replaces only what its scope covers.
  dispatch({ type: "SET_INPUT_DIR", inputDir });
  dispatch({ type: "START_RUN", scope });
  // Named before the output paths are fetched: from here on this run has no scan stage, and the
  // title bar would otherwise name one for as long as that call takes.
  dispatch({ type: "SET_RUN_STAGE", stage: 2 });
  dispatch({ type: "LOG", text: text.run.startedScope(scope) });

  const paths = await resolvePaths();
  if (paths === null) {
    return;
  }
  // The project file describes the folder: it was scanned on opening, or just above for the
  // assets written since.
  const lint = await runLint(inputDir, paths, scope);
  if (lint === null || abandoned()) {
    return;
  }
  if (lint.reason !== null) {
    // The notice names the failure and the first line of its reason, and leaves the findings on
    // screen unmentioned: the lint writes two artefacts, and one can have been read and merged
    // while the other was left unread. The run log carries which artefact failed and the whole
    // reason.
    notify(text.run.scopeFailed(scope, lint.reason.split(/\r?\n/)[0]), true);
  }
  dispatch({ type: "FINISH_RUN", failed: lint.reason !== null, lint: "scoped" });
}
