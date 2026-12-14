/**
 * Running the analysis: scan, then lint, reporting progress and honouring a cancel.
 *
 * The scan stands on its own, because opening a folder only lists what is in it; lint, which writes
 * both the code and the SQL findings in one run, is what the analysis adds. A scoped run is lint
 * alone, preceded by a scan only when assets were written since the last scan read them: the folder
 * was scanned when it was opened, and only the findings of the chosen asset or folder are asked for
 * again.
 *
 * Each stage's artefact is read as soon as that stage finishes, so a run that is cancelled halfway
 * leaves the stages that did finish on screen. The killed stage's artefact is not read at all: the
 * engine was stopped before writing it, and reading it would report a failure that never happened.
 * A cancel that lands between stages, with nothing running, only keeps the next stage from starting.
 * A non-zero exit code carries the severity of the findings and counts as a normal finish. A stage
 * fails when the call is rejected, when its artefact cannot be read, or when the engine printed no
 * summary line — which is how a crashed run is told apart from a finished one that found nothing.
 */

import { useCallback } from "react";
import type { EngineOutputPaths } from "../../../shared/ipc";
import { api } from "../api";
import { lintStage, scanStage, scopedRun } from "./analysisStages";
import { useProject, useProjectDispatch } from "./projectStore";
import { useSettings } from "./settingsStore";
import { useStageTools, type Dispatch } from "./useStageTools";
import type { Notify } from "./useShellStartup";
import { useWholeFolderRuns } from "./useWholeFolderRuns";

export interface Analysis {
  /** Runs the scan alone against the given folder, which is what opening a folder does. */
  scan(inputDir: string): Promise<void>;
  /**
   * Scans the whole folder again because assets were written since the last scan, so the structure
   * the project file holds — the paragraphs, the flows, the inventory — is that of the files as they
   * now stand.
   * The findings on screen stay: no lint runs, and the scan reads none.
   */
  refresh(inputDir: string): Promise<void>;
  /** Runs both stages against the whole folder. */
  run(inputDir: string): Promise<void>;
  /**
   * Runs lint over one asset or one folder inside the asset folder, given as a path relative to
   * it, after a scan where assets were written since the last one. The findings it returns replace
   * the ones under that path and leave the rest standing; a run that fails analysed nothing, so
   * every finding stays and a notification reports the failure.
   */
  runScope(inputDir: string, scope: string): Promise<void>;
  /**
   * Stops the analysis: it kills the stage's engine when one is running, and keeps any later stage
   * from starting. The stages already finished keep their results.
   */
  cancel(): Promise<void>;
  /** Whether a run is in progress. */
  running: boolean;
}

export function useAnalysis(notify: Notify): Analysis {
  const project = useProject();
  const dispatch = useProjectDispatch() as Dispatch;
  const settings = useSettings();
  const tools = useStageTools(project, dispatch, settings);
  const { cancelled, stageInFlight, endWait, launch, stage, logStderr, stageFailed, stopped } =
    tools;
  const { abandoned, options, resolvePaths } = tools;

  /**
   * Stage 1, which the whole-folder entry points start with. Null means the run is already over:
   * the output paths could not be resolved, or the scan was cancelled.
   */
  const runScan = useCallback(
    (inputDir: string, keepFindings = false) =>
      scanStage(tools, dispatch, inputDir, keepFindings),
    [dispatch, launch, logStderr, options, resolvePaths, stage, stageFailed, stopped],
  );

  /**
   * Stage 2: lint. One engine run writes both the code and the SQL findings; a scope confines it to
   * one asset or one folder. Null means a cancel killed it and the run is over; otherwise the answer
   * carries why the stage failed, with a null reason when it finished.
   */
  const runLint = useCallback(
    (inputDir: string, paths: EngineOutputPaths, scope?: string) =>
      lintStage(tools, dispatch, inputDir, paths, scope),
    [dispatch, launch, logStderr, options, stage, stageFailed, stopped],
  );

  const writesNow = project.staleWrites;
  const staleNow = project.structureStale.length > 0;
  const { scanFolder, scan, refresh, run } = useWholeFolderRuns(
    dispatch,
    abandoned,
    runScan,
    runLint,
    writesNow,
  );

  const runScope = useCallback(
    (inputDir: string, scope: string): Promise<void> =>
      scopedRun(tools, { scanFolder, runLint }, { dispatch, notify, staleNow }, inputDir, scope),
    [abandoned, dispatch, notify, resolvePaths, runLint, scanFolder, staleNow],
  );

  const cancel = useCallback(async (): Promise<void> => {
    cancelled.current = true;
    // While a stage waits for a view's run to end, that run is the engine in flight, and it is the
    // view's own: it runs on, and the stage stops waiting for it and ends the run.
    endWait.current?.();
    if (stageInFlight.current) {
      await api().cancel();
    }
  }, []);

  return { scan, refresh, run, runScope, cancel, running: project.mode === "running" };
}
