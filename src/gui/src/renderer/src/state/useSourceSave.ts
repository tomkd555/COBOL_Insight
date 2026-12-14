/**
 * Writing edited source back over the original.
 *
 * Node cannot encode Shift_JIS or EBCDIC, so the engine's `save` does the write; the renderer hands
 * over the full edited text and the engine rewrites only the lines that differ, carrying the
 * untouched ones across as their original bytes.
 *
 * Before a checked write the file's stamp is compared with the one taken when it was decoded or last
 * written: once here, and once more in main when the save's turn comes, since a save can wait behind
 * a scan. A file that changed underneath is kept as it is, and the caller is asked what to do with
 * the draft; an overwrite writes without the check.
 *
 * The saves of one tab run one after another, and each reads the tab's draft and stamp when its turn
 * comes, so a second save never measures the file against the stamp the first one is replacing.
 */

import { useCallback, useMemo, useRef, useState } from "react";
import { artifactItems, useProject, useProjectDispatch } from "./projectStore";
import { useSettings } from "./settingsStore";
import { useWorkbench, useWorkbenchDispatch } from "./workbenchStore";
import { dirtySourceTabs } from "./sourceWrites";
import { useConflictActions } from "./useConflictActions";
import { useTabSave } from "./useTabSave";

/** A save that stopped because the original had changed since it was read. */
export interface SaveConflict {
  readonly tabId: string;
  readonly path: string;
  /** The unsaved text. */
  readonly draft: string;
  /** The file as it now stands on disk, once "show the difference" has fetched it. */
  readonly diskText: string | null;
}

export interface SourceSave {
  /**
   * Saves one tab, asking first when the original has changed underneath. Resolves true only when
   * the file was written: a conflict and a failed write both leave the draft where it was, and a
   * caller that closes the tab afterwards would otherwise throw the edit away.
   */
  save(tabId: string): Promise<boolean>;
  /** Saves every tab that holds unsaved edits, one after another. */
  saveAll(): Promise<void>;
  /** Throws the tab's edits away and takes the file as it stands on disk. */
  reload(tabId: string): Promise<void>;
  readonly conflict: SaveConflict | null;
  /** Writes the draft over the changed original anyway. */
  overwrite(): void;
  /** Fetches the current file so the two can be compared. */
  showConflictDiff(): void;
  dismissConflict(): void;
  /** Whether anything is unsaved, so the commands can say when they apply. */
  readonly hasDirty: boolean;
  /** Whether a save of every tab is under way, so a scan can wait for the last of its writes. */
  readonly savingAll: boolean;
}

export function useSourceSave(notify: (message: string, failed?: boolean) => void): SourceSave {
  const project = useProject();
  const projectDispatch = useProjectDispatch();
  const settings = useSettings();
  const workbench = useWorkbench();
  const workbenchDispatch = useWorkbenchDispatch();
  const [conflict, setConflict] = useState<SaveConflict | null>(null);
  const [savingAll, setSavingAll] = useState(false);
  const savingAllRef = useRef(false);
  /** The drafts as they stand now: a save reads them at its turn, after the awaits before it. */
  const workbenchRef = useRef(workbench);
  workbenchRef.current = workbench;
  /** The last save asked for on each tab, settled or not; the next one on that tab waits for it. */
  const tabTurns = useRef(new Map<string, Promise<void>>());

  const inputDir = project.inputDir;
  const dbPath = project.dbPath;
  const inventory = artifactItems(project.inventory);

  /** The codepage to pin for one asset: the manual override, else the shell's default, else none. */
  const codepageFor = useCallback(
    (path: string): string | undefined => {
      const override = project.codepageOverrides[path] ?? "";
      const charset = override === "" ? settings.defaultEncoding : override;
      return charset === "" ? undefined : charset;
    },
    [project.codepageOverrides, settings.defaultEncoding],
  );
  const { save, inTabTurn, write } = useTabSave({ tabTurns, inputDir, dbPath, codepageFor, notify, settings, inventory, workbenchRef, workbenchDispatch, projectDispatch, setConflict });
  const { saveAll, reload, overwrite, showConflictDiff } = useConflictActions({ savingAllRef, setSavingAll, workbenchRef, save, notify, inputDir, dbPath, codepageFor, workbenchDispatch, conflict, setConflict, inTabTurn, write });

  const dismissConflict = useCallback((): void => setConflict(null), []);

  const hasDirty = useMemo(() => dirtySourceTabs(workbench).length > 0, [workbench]);

  return {
    save,
    saveAll,
    reload,
    conflict,
    overwrite,
    showConflictDiff,
    dismissConflict,
    hasDirty,
    savingAll,
  };
}
