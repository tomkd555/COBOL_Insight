import type { Analysis } from "./state/useAnalysis";
import { type ProjectState, artifactItems } from "./state/projectStore";
import type { SourceSave } from "./state/useSourceSave";
import {
  type WorkbenchAction,
  type WorkbenchState,
  fixTab,
  sourceTab,
} from "./state/workbenchStore";
import { useCallback, useRef } from "react";
import { api, errorMessage } from "./api";
import { text } from "./i18n/text";
import { assetTypeOf } from "./model/assetTree";
import { forgetDocument } from "./model/openDocuments";
import { disposeModel } from "./vendor/monacoModels";

/** What the shell does on the reader's request: open an asset or a fix, close a tab, run, pick a folder. */
export function useShellActions({
  workbenchDispatch,
  project,
  notify,
  workbench,
  analysis,
  sourceSave,
}: {
  workbenchDispatch: React.Dispatch<WorkbenchAction>;
  project: ProjectState;
  notify: (message: string, failed?: boolean) => void;
  workbench: WorkbenchState;
  analysis: Analysis;
  sourceSave: SourceSave;
}): { runAnalysis: () => void; runAnalysisAll: () => void; selectFolder: () => void; openAsset: (path: string, line: number | null) => void; showFix: (path: string) => void; closeTab: (id: string) => void } {
const openAsset = useCallback(
  (path: string, line: number | null): void => {
    workbenchDispatch({ type: "OPEN_TAB", tab: sourceTab(path, line) });
  },
  [workbenchDispatch],
);

const showFix = useCallback(
  (path: string): void => {
    workbenchDispatch({ type: "OPEN_TAB", tab: fixTab(path) });
  },
  [workbenchDispatch],
);

/** Closes a tab for good, releasing the text model and the decode it was holding. */
const closeTab = useCallback(
  (id: string): void => {
    workbenchDispatch({ type: "CLOSE_TAB", id });
    disposeModel(id);
    forgetDocument(id);
  },
  [workbenchDispatch],
);

/** Analyses what the explorer has selected: one asset, or everything under one folder. */
const runAnalysis = useCallback((): void => {
  if (project.inputDir === null) {
    notify(text.run.noFolder, true);
    return;
  }
  const selection = workbench.selection;
  if (selection === null) {
    notify(text.run.noSelection, true);
    return;
  }
  // A copybook is checked only through the programs that copy it, so a scope holding no program
  // leaves the engine nothing to parse and its empty result would erase the findings those
  // copybooks genuinely have. The test runs over the whole scope, whatever item is selected,
  // because a folder of copybooks is as empty a scope as one copybook.
  const analysable = artifactItems(project.inventory).some(
    (item) =>
      (item.path === selection.path || item.path.startsWith(`${selection.path}/`)) &&
      assetTypeOf(item.type) !== "copybook",
  );
  if (!analysable) {
    notify(text.run.copybookSelection, true);
    return;
  }
  void analysis.runScope(project.inputDir, selection.path);
}, [analysis, project.inputDir, project.inventory, workbench.selection, notify]);

const runAnalysisAll = useCallback((): void => {
  if (project.inputDir === null) {
    notify(text.run.noFolder, true);
    return;
  }
  void analysis.run(project.inputDir);
}, [analysis, project.inputDir, notify]);

/**
 * Whether a run is in progress now. The folder dialog stays open for as long as the user takes,
 * and the scan after a save can start meanwhile; the answer is checked against this, which the
 * closure that opened the dialog would hold as it stood then.
 */
const runningRef = useRef(false);
runningRef.current = project.mode === "running";

const selectFolder = useCallback((): void => {
  api()
    .selectFolder()
    .then((folder) => {
      if (folder === null) {
        return;
      }
      // One run at a time: a folder chosen while a run goes is refused, as the folder button is
      // while the run shows, and the user opens it again once the run has ended.
      if (runningRef.current) {
        notify(text.run.folderWhileRunning, true);
        return;
      }
      if (folder !== project.inputDir) {
        // A tab id holds the path relative to the asset folder and nothing else, so the same
        // relative path in the new folder would inherit this folder's draft and be written over
        // with it. Every tab therefore goes, together with its model and its decode — and an
        // unsaved edit is never thrown away on the way: the switch waits for it to be settled.
        if (sourceSave.hasDirty) {
          notify(text.save.dirtyBeforeFolderChange, true);
          return;
        }
        for (const tab of workbench.tabs) {
          disposeModel(tab.id);
          forgetDocument(tab.id);
        }
        workbenchDispatch({ type: "CLOSE_ALL_TABS" });
      }
      // Opening a folder lists what is in it and stops there. Detecting the findings can take
      // minutes on a large folder, and it is the analysis the user asks for by name.
      void analysis.scan(folder);
    })
    .catch((error: unknown) => notify(errorMessage(error), true));
}, [analysis, workbenchDispatch, project.inputDir, workbench.tabs, sourceSave.hasDirty, notify]);
  return { runAnalysis, runAnalysisAll, selectFolder, openAsset, showFix, closeTab };
}
