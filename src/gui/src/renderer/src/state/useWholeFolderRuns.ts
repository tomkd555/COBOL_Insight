/** The whole-folder entry points of an analysis: the scan alone, the rescan, and scan then lint. */

import { useCallback } from "react";
import type { EngineOutputPaths } from "../../../shared/ipc";
import { text } from "../i18n/text";
import type { Dispatch, ScanOutcome } from "./useStageTools";

/** The whole-folder runs, and the scan they share with a scoped run. */
export interface WholeFolderRuns {
  readonly scanFolder: (
    inputDir: string,
    options: { keepFindings: boolean },
  ) => Promise<ScanOutcome | null>;
  readonly scan: (inputDir: string) => Promise<void>;
  readonly refresh: (inputDir: string) => Promise<void>;
  readonly run: (inputDir: string) => Promise<void>;
}

export function useWholeFolderRuns(
  dispatch: Dispatch,
  abandoned: () => boolean,
  runScan: (inputDir: string, keepFindings?: boolean) => Promise<ScanOutcome | null>,
  runLint: (inputDir: string, paths: EngineOutputPaths) => Promise<{ reason: string | null } | null>,
  writesNow: number,
): WholeFolderRuns {
  /**
   * Stage 1, with its outcome recorded against the writes it started from: what had been written by
   * then is what the scan read, and a write made while it ran keeps the assets stale. The record is
   * made after a failed or stopped scan too: it sets `staleTried`, which ends `structureScanDue`, so
   * the effect in App.tsx that starts the scan after a write leaves it until the next write.
   */
  const scanFolder = useCallback(
    async (
      inputDir: string,
      { keepFindings }: { keepFindings: boolean },
    ): Promise<ScanOutcome | null> => {
      const writes = writesNow;
      let scanned: ScanOutcome | null = null;
      try {
        scanned = await runScan(inputDir, keepFindings);
        return scanned;
      } finally {
        dispatch({
          type: "STRUCTURE_SCANNED",
          writes,
          ok: scanned !== null && !scanned.failed,
        });
      }
    },
    [dispatch, runScan, writesNow],
  );

  const scan = useCallback(
    async (inputDir: string): Promise<void> => {
      const scanned = await scanFolder(inputDir, { keepFindings: false });
      if (scanned !== null && !abandoned()) {
        dispatch({ type: "FINISH_RUN", failed: scanned.failed });
      }
    },
    [abandoned, dispatch, scanFolder],
  );

  const refresh = useCallback(
    async (inputDir: string): Promise<void> => {
      const scanned = await scanFolder(inputDir, { keepFindings: true });
      if (scanned !== null && !abandoned()) {
        dispatch({ type: "FINISH_RUN", failed: scanned.failed });
      }
    },
    [abandoned, dispatch, scanFolder],
  );

  const run = useCallback(
    async (inputDir: string): Promise<void> => {
      dispatch({ type: "LOG", text: text.run.started });
      const scanned = await scanFolder(inputDir, { keepFindings: false });
      if (scanned === null || abandoned()) {
        return;
      }
      if (scanned.failed) {
        // A scan that failed left no project file, so the explorer, the graph and the report say
        // the folder could not be read. Linting it anyway would fill the problems panel with
        // findings for assets the rest of the shell cannot show.
        dispatch({ type: "FINISH_RUN", failed: true });
        return;
      }
      const lint = await runLint(inputDir, scanned.paths);
      if (lint === null || abandoned()) {
        return;
      }
      dispatch({ type: "FINISH_RUN", failed: lint.reason !== null, lint: "whole" });
    },
    [abandoned, dispatch, runLint, scanFolder],
  );

  return { scanFolder, scan, refresh, run };
}
