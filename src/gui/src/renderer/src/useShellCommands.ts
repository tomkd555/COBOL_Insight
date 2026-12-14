import type { Analysis } from "./state/useAnalysis";
import { type ProjectState, structureScanDue } from "./state/projectStore";
import type { SourceSave } from "./state/useSourceSave";
import { type WorkbenchAction, type WorkbenchState, isTabDirty } from "./state/workbenchStore";
import { useCallback, useEffect, useMemo } from "react";
import { errorMessage } from "./api";
import { buildCommands, type Command } from "./state/commands";
import { closeDecision } from "./model/closeGuard";

/** The commands of the palette, and the scan the shell runs again after a write. */
export function useShellCommands({
  analysis,
  project,
  sourceSave,
  notify,
  workbench,
  closeTab,
  setPendingClose,
  workbenchDispatch,
  selectFolder,
  runAnalysis,
  runAnalysisAll,
}: {
  analysis: Analysis;
  project: ProjectState;
  sourceSave: SourceSave;
  notify: (message: string, failed?: boolean) => void;
  workbench: WorkbenchState;
  closeTab: (id: string) => void;
  setPendingClose: React.Dispatch<React.SetStateAction<string | null>>;
  workbenchDispatch: React.Dispatch<WorkbenchAction>;
  selectFolder: () => void;
  runAnalysis: () => void;
  runAnalysisAll: () => void;
}): { cancelAnalysis: () => void; requestCloseTab: (id: string) => void; commands: Command[] } {
// An asset written into the folder — a save, a paste — leaves the project file describing it as it
// was. The scan is run again for it once nothing else is running, so one engine runs at a time and
// a save made during a run is picked up when that run ends. A save of every tab is waited for, so
// its writes are read by one scan. A scan that failed waits for the next write. No lint is part
// of it.
const refreshStructure = analysis.refresh;
const structurePending =
  structureScanDue(project) && project.mode !== "running" && !sourceSave.savingAll;
useEffect(() => {
  if (structurePending && project.inputDir !== null) {
    void refreshStructure(project.inputDir);
  }
}, [structurePending, project.inputDir, refreshStructure]);

const cancelAnalysis = useCallback((): void => {
  analysis.cancel().catch((error: unknown) => notify(errorMessage(error), true));
}, [analysis, notify]);

/** Closes a tab, asking first when it holds unsaved edits. */
const requestCloseTab = useCallback(
  (id: string): void => {
    if (closeDecision(isTabDirty(workbench, id)) === "close") {
      closeTab(id);
    } else {
      setPendingClose(id);
    }
  },
  [workbench, closeTab],
);

const saveActiveTab = useCallback((): void => {
  if (workbench.activeTabId !== null) {
    void sourceSave.save(workbench.activeTabId);
  }
}, [workbench.activeTabId, sourceSave]);

const saveAllTabs = useCallback((): void => {
  void sourceSave.saveAll();
}, [sourceSave]);

const commands: Command[] = useMemo(
  () =>
    buildCommands({
      project,
      workbench,
      workbenchDispatch,
      selectFolder,
      runAnalysis,
      runAnalysisAll,
      cancelAnalysis,
      requestCloseTab,
      saveActiveTab,
      saveAllTabs,
      hasDirty: sourceSave.hasDirty,
    }),
  // project as a whole changes on every run-log line; only the fields buildCommands actually reads
  // (mode, inputDir, inventory) decide whether a command applies, so only those are listed here —
  // otherwise every log line during a run would rebuild the list and re-register the key listener.
  // eslint-disable-next-line react-hooks/exhaustive-deps
  [
    project.mode,
    project.inputDir,
    project.inventory,
    workbench,
    workbenchDispatch,
    selectFolder,
    runAnalysis,
    runAnalysisAll,
    cancelAnalysis,
    requestCloseTab,
    saveActiveTab,
    saveAllTabs,
    sourceSave.hasDirty,
  ],
);
  return { cancelAnalysis, requestCloseTab, commands };
}
