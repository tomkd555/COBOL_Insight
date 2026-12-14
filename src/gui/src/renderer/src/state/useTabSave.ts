import type { AssetInventoryItem, SourceStamp } from "../../../shared/ipc";
import type { ProjectAction } from "./projectStore";
import type { SaveConflict } from "./useSourceSave";
import type { SettingsState } from "./settingsStore";
import type { WorkbenchAction, WorkbenchState } from "./workbenchStore";
import { useCallback } from "react";
import { api, errorMessage } from "../api";
import { text } from "../i18n/text";
import { openDocument } from "../model/openDocuments";
import { isStale } from "../model/save";
import { inTabTurnOf, unsavedText, writeDraft } from "./sourceWrites";

/** Saves one tab in its turn: the stamp check, the write and what follows it. */
export function useTabSave({
  tabTurns,
  inputDir,
  dbPath,
  codepageFor,
  notify,
  settings,
  inventory,
  workbenchRef,
  workbenchDispatch,
  projectDispatch,
  setConflict,
}: {
  tabTurns: React.RefObject<Map<string, Promise<void>>>;
  inputDir: string | null;
  dbPath: string | null;
  codepageFor: (path: string) => string | undefined;
  notify: (message: string, failed?: boolean) => void;
  settings: SettingsState;
  inventory: readonly AssetInventoryItem[];
  workbenchRef: React.RefObject<WorkbenchState>;
  workbenchDispatch: React.Dispatch<WorkbenchAction>;
  projectDispatch: React.Dispatch<ProjectAction>;
  setConflict: React.Dispatch<React.SetStateAction<SaveConflict | null>>;
}): { save: (tabId: string) => Promise<boolean>; inTabTurn: <T>(tabId: string, task: (waited: boolean) => Promise<T>) => Promise<T>; write: (tabId: string, checked: boolean) => Promise<boolean> } {
/**
 * Runs a task once the saves asked for on the same tab before it have settled. `waited` tells the
 * task whether there was one to wait for.
 */
const inTabTurn = useCallback(
  <T>(tabId: string, task: (waited: boolean) => Promise<T>): Promise<T> =>
    inTabTurnOf(tabTurns.current, tabId, task),
  [],
);

/**
 * Writes one tab's draft as it stands now. With `checked`, main compares the tab's stamp with the
 * original once the save's turn comes, and a change found there raises the conflict; without it,
 * the write goes over whatever is on disk. True when the original was rewritten.
 */
const write = useCallback(
  (tabId: string, checked: boolean): Promise<boolean> =>
    writeDraft(
      {
        inputDir,
        dbPath,
        codepageFor,
        notify,
        copybookPaths: settings.copybookPaths,
        inventory,
        workbenchRef,
        workbenchDispatch,
        projectDispatch,
        setConflict,
      },
      tabId,
      checked,
    ),
  [
    inputDir,
    codepageFor,
    settings.copybookPaths,
    inventory,
    workbenchDispatch,
    projectDispatch,
    notify,
  ],
);

const save = useCallback(
  (tabId: string): Promise<boolean> =>
    inTabTurn(tabId, async (waited) => {
      const document = openDocument(tabId);
      const draft = unsavedText(workbenchRef.current, tabId);
      if (inputDir === null || document === null) {
        return false;
      }
      if (draft === null) {
        // A save that waited for one before it finds that one wrote everything there was.
        if (waited) {
          return true;
        }
        notify(text.save.nothingToSave);
        return false;
      }
      let current: SourceStamp | null;
      try {
        current = await api().stat({ baseDir: inputDir, path: document.path });
      } catch (error: unknown) {
        notify(text.save.failed(document.path, errorMessage(error)), true);
        return false;
      }
      if (isStale(document.stamp, current)) {
        setConflict({ tabId, path: document.path, draft, diskText: null });
        return false;
      }
      return write(tabId, true);
    }),
  [inputDir, inTabTurn, write, notify],
);
  return { save, inTabTurn, write };
}
