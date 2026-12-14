import type { SaveConflict } from "./useSourceSave";
import type { WorkbenchAction, WorkbenchState } from "./workbenchStore";
import { useCallback } from "react";
import { text } from "../i18n/text";
import { fetchDiskText, reloadTab, saveEvery, unsavedText } from "./sourceWrites";

/** Saving every tab, reloading one, and the answers to a save conflict. */
export function useConflictActions({
  savingAllRef,
  setSavingAll,
  workbenchRef,
  save,
  notify,
  inputDir,
  dbPath,
  codepageFor,
  workbenchDispatch,
  conflict,
  setConflict,
  inTabTurn,
  write,
}: {
  savingAllRef: React.RefObject<boolean>;
  setSavingAll: React.Dispatch<React.SetStateAction<boolean>>;
  workbenchRef: React.RefObject<WorkbenchState>;
  save: (tabId: string) => Promise<boolean>;
  notify: (message: string, failed?: boolean) => void;
  inputDir: string | null;
  dbPath: string | null;
  codepageFor: (path: string) => string | undefined;
  workbenchDispatch: React.Dispatch<WorkbenchAction>;
  conflict: SaveConflict | null;
  setConflict: React.Dispatch<React.SetStateAction<SaveConflict | null>>;
  inTabTurn: <T>(tabId: string, task: (waited: boolean) => Promise<T>) => Promise<T>;
  write: (tabId: string, checked: boolean) => Promise<boolean>;
}): { saveAll: () => Promise<void>; reload: (tabId: string) => Promise<void>; overwrite: () => void; showConflictDiff: () => void } {
/**
 * Saves every dirty tab one after another. They are not run together: the engine serialises saves
 * anyway, and a failure part-way through should leave the remaining drafts untouched.
 *
 * The first tab left unsaved stops the run. A conflict is answered in a dialog holding one tab's
 * draft, so carrying on would replace the question with the next tab's and leave the first
 * unanswered and unreported. Each tab is looked at when its turn comes and again after its save:
 * one closed or saved in the meantime is passed over, and the count of what remains holds only the
 * tabs still open and unsaved.
 */
const saveAll = useCallback(async (): Promise<void> => {
  // One run at a time: a second one would write the same drafts and end the first one's mark.
  if (savingAllRef.current) {
    return;
  }
  savingAllRef.current = true;
  setSavingAll(true);
  try {
    await saveEvery(workbenchRef, save, notify);
  } finally {
    savingAllRef.current = false;
    setSavingAll(false);
  }
}, [save, notify]);

const reload = useCallback(
  (tabId: string): Promise<void> =>
    reloadTab({ inputDir, dbPath, codepageFor, notify }, workbenchDispatch, tabId),
  [inputDir, dbPath, codepageFor, workbenchDispatch, notify],
);

const overwrite = useCallback((): void => {
  if (conflict === null) {
    return;
  }
  const tabId = conflict.tabId;
  setConflict(null);
  void inTabTurn(tabId, async () => {
    // The draft can have been saved or thrown away while the dialog was open.
    if (unsavedText(workbenchRef.current, tabId) === null) {
      notify(text.save.nothingToSave);
      return false;
    }
    return write(tabId, false);
  });
}, [conflict, inTabTurn, write, notify]);

const showConflictDiff = useCallback((): void => {
  if (conflict === null || inputDir === null) {
    return;
  }
  fetchDiskText({ inputDir, dbPath, codepageFor, notify }, conflict.path, (diskText) =>
    setConflict((current) => (current === null ? null : { ...current, diskText })),
  );
}, [conflict, inputDir, dbPath, codepageFor, notify]);
  return { saveAll, reload, overwrite, showConflictDiff };
}
