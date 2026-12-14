/** The refs and callbacks the stages of an analysis share: launching the engine, logging and cancels. */

import { useCallback, useRef, type MutableRefObject } from "react";
import type {
  EngineCommonOptions,
  EngineInvocation,
  EngineOutputPaths,
  EngineResult,
} from "../../../shared/ipc";
import { api, errorMessage } from "../api";
import { text } from "../i18n/text";
import type { ProjectAction, ProjectState, RunStage } from "./projectStore";
import { viewRunsSettled } from "./engineGate";
import type { SettingsState } from "./settingsStore";

export type Dispatch = (action: ProjectAction) => void;

/** What the scan leaves behind: where the artefacts are, and whether the stage failed. */
export interface ScanOutcome {
  paths: EngineOutputPaths;
  failed: boolean;
}

/** The engine's stderr as log lines. Blank lines carry nothing and are dropped. */
function stderrLines(stderr: string): string[] {
  return stderr
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter((line) => line !== "");
}

/** Whether the engine wrote anything to stderr, which is what the run log already carries. */
export function hasStderr(stderr: string): boolean {
  return stderrLines(stderr).length > 0;
}

/**
 * Reads one artefact. A failure becomes an error state, kept apart from an empty list so the screen
 * shows it as a failure.
 */
export async function readStage<T>(
  read: () => Promise<T[]>,
  onResult: (result: { status: "ready"; items: T[] } | { status: "error"; message: string }) => void,
): Promise<boolean> {
  try {
    onResult({ status: "ready", items: await read() });
    return true;
  } catch (error) {
    onResult({ status: "error", message: errorMessage(error) });
    return false;
  }
}

/** What the stages of an analysis share. */
export interface StageTools {
  readonly cancelled: MutableRefObject<boolean>;
  readonly stageInFlight: MutableRefObject<boolean>;
  readonly endWait: MutableRefObject<(() => void) | null>;
  readonly launch: (invocation: EngineInvocation) => Promise<EngineResult>;
  readonly stage: (index: RunStage, label: string) => void;
  readonly logStderr: (stderr: string) => void;
  readonly stageFailed: (label: string, reason?: string) => void;
  readonly stopped: (label: string) => boolean;
  readonly abandoned: () => boolean;
  readonly options: (inputDir: string, paths: EngineOutputPaths) => EngineCommonOptions;
  readonly resolvePaths: () => Promise<EngineOutputPaths | null>;
}

export function useStageTools(
  project: ProjectState,
  dispatch: Dispatch,
  settings: SettingsState,
): StageTools {
  /** Set while a cancel is pending, so the remaining stages are skipped. */
  const cancelled = useRef(false);
  /** Whether a stage of the analysis has its engine running, which is what a cancel stops. */
  const stageInFlight = useRef(false);
  /** Ends a stage's wait for the views' runs; set while a stage waits. */
  const endWait = useRef<(() => void) | null>(null);

  /**
   * Launches the engine for one stage, after any run a view started has ended. A cancel that came
   * at any point before the launch launches nothing, and one that comes during that wait ends the
   * wait at once: the empty result is handed to the caller, whose `stopped` check then ends the run.
   */
  const launch = useCallback(async (invocation: EngineInvocation): Promise<EngineResult> => {
    const waitEnded = new Promise<void>((resolve) => {
      endWait.current = resolve;
    });
    await Promise.race([viewRunsSettled(), waitEnded]);
    endWait.current = null;
    if (cancelled.current) {
      return {
        subcommand: invocation.subcommand,
        exitCode: -1,
        summary: null,
        stdout: "",
        stderr: "",
        outputs: {},
      };
    }
    stageInFlight.current = true;
    try {
      return await api().run(invocation);
    } finally {
      stageInFlight.current = false;
    }
  }, []);

  const stage = useCallback(
    (index: RunStage, label: string): void => {
      dispatch({ type: "SET_RUN_STAGE", stage: index });
      dispatch({ type: "LOG", text: text.run.stageStarted(label) });
    },
    [dispatch],
  );

  /**
   * The engine's stderr into the run log. The discovery warnings (a file of undecided kind, the
   * file ceiling, an unreadable file) are printed there and reach the screen nowhere else.
   */
  const logStderr = useCallback(
    (stderr: string): void => {
      for (const line of stderrLines(stderr)) {
        dispatch({ type: "LOG", text: line });
      }
    },
    [dispatch],
  );

  /**
   * A stage that did not finish: what failed, and its reason on the line below. The reason is left
   * out where it is already in the log — the engine's stderr is written there line by line, and
   * repeating its last lines underneath would say the same thing twice.
   */
  const stageFailed = useCallback(
    (label: string, reason?: string): void => {
      dispatch({ type: "LOG", text: text.run.stageFailed(label), failed: true });
      if (reason !== undefined) {
        dispatch({ type: "LOG", text: reason, failed: true });
      }
    },
    [dispatch],
  );

  /**
   * Whether a cancel arrived while that stage was running, in which case the run is over. The engine
   * was killed before it wrote its artefact, or was never launched, so the caller stops here: reading
   * the absent artefact would report as a failure what the user did deliberately.
   */
  const stopped = useCallback(
    (label: string): boolean => {
      if (!cancelled.current) {
        return false;
      }
      dispatch({ type: "CANCEL_RUN" });
      dispatch({ type: "LOG", text: text.run.stageCancelled(label) });
      dispatch({ type: "LOG", text: text.run.cancelled });
      return true;
    },
    [dispatch],
  );

  /**
   * Whether a cancel arrived between two stages — while an artefact was being read, or after a stage
   * had already failed. Nothing was killed, so no stage is reported as cancelled; the next one is
   * simply not started.
   */
  const abandoned = useCallback((): boolean => {
    if (!cancelled.current) {
      return false;
    }
    dispatch({ type: "CANCEL_RUN" });
    dispatch({ type: "LOG", text: text.run.cancelled });
    return true;
  }, [dispatch]);

  const options = useCallback(
    (inputDir: string, paths: EngineOutputPaths): EngineCommonOptions => ({
      inputDir,
      copybookPaths: [...settings.copybookPaths],
      codepageOverrides: project.codepageOverrides,
      rulesFile: paths.rules,
    }),
    [project.codepageOverrides, settings.copybookPaths],
  );

  /** Where the artefacts go. Null means the run is over before any stage started. */
  const resolvePaths = useCallback(async (): Promise<EngineOutputPaths | null> => {
    try {
      const paths = await api().outputPaths();
      dispatch({ type: "SET_OUTPUT_PATHS", paths });
      return paths;
    } catch (error) {
      dispatch({ type: "LOG", text: errorMessage(error), failed: true });
      dispatch({ type: "FINISH_RUN", failed: true });
      return null;
    }
  }, [dispatch]);

  return {
    cancelled,
    stageInFlight,
    endWait,
    launch,
    stage,
    logStderr,
    stageFailed,
    stopped,
    abandoned,
    options,
    resolvePaths,
  };
}
