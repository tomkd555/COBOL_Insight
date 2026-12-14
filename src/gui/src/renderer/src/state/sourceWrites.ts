/** The steps of a save the useSourceSave hook runs: a tab's turn, the write, the reload and the rest. */

import type { Dispatch, MutableRefObject } from "react";
import type { AssetInventoryItem, DecodeResult, SaveResult } from "../../../shared/ipc";
import { api, errorMessage } from "../api";
import { text } from "../i18n/text";
import type { ProjectAction } from "./projectStore";
import { draftOf, type WorkbenchAction, type WorkbenchState } from "./workbenchStore";
import { openDocument, rememberDocument, rememberStamp } from "../model/openDocuments";
import { saveOutcomeOf } from "../model/save";
import { existingModel, resetModel } from "../vendor/monacoModels";
import type { SaveConflict } from "./useSourceSave";

/**
 * A tab's draft, or null where there is nothing to write: no draft, or one equal to what the tab
 * last read or wrote (a save that has just written it, before the store has caught up).
 */
export function unsavedText(workbench: WorkbenchState, tabId: string): string | null {
  const draft = draftOf(workbench, tabId);
  return draft === null || draft === openDocument(tabId)?.text ? null : draft;
}

/** Whether a source tab is still open and still holds something to write. */
export function stillUnsaved(workbench: WorkbenchState, tabId: string): boolean {
  return workbench.tabs.some((tab) => tab.id === tabId) && unsavedText(workbench, tabId) !== null;
}

/** The source tabs that hold unsaved edits, in tab order. */
export function dirtySourceTabs(workbench: WorkbenchState): string[] {
  return workbench.tabs
    .filter((tab) => tab.kind === "source" && draftOf(workbench, tab.id) !== null)
    .map((tab) => tab.id);
}

/** What the steps of a save read and whom they tell. */
export interface SaveDeps {
  readonly inputDir: string | null;
  readonly dbPath: string | null;
  readonly codepageFor: (path: string) => string | undefined;
  readonly notify: (message: string, failed?: boolean) => void;
}

/** What a write reads besides, and the stores and dialog it reports to. */
export interface WriteDeps extends SaveDeps {
  readonly copybookPaths: readonly string[];
  readonly inventory: readonly AssetInventoryItem[];
  readonly workbenchRef: MutableRefObject<WorkbenchState>;
  readonly workbenchDispatch: Dispatch<WorkbenchAction>;
  readonly projectDispatch: Dispatch<ProjectAction>;
  readonly setConflict: (conflict: SaveConflict) => void;
}

/**
 * Runs a task once the saves asked for on the same tab before it have settled. `waited` tells the
 * task whether there was one to wait for.
 */
export function inTabTurnOf<T>(
  tabTurns: Map<string, Promise<void>>,
  tabId: string,
  task: (waited: boolean) => Promise<T>,
): Promise<T> {
  const before = tabTurns.get(tabId);
  const run = (before ?? Promise.resolve()).then(() => task(before !== undefined));
  const after = run.then(
    () => undefined,
    () => undefined,
  );
  tabTurns.set(tabId, after);
  void after.then(() => {
    if (tabTurns.get(tabId) === after) {
      tabTurns.delete(tabId);
    }
  });
  return run;
}

/**
 * Writes one tab's draft as it stands now. With `checked`, main compares the tab's stamp with the
 * original once the save's turn comes, and a change found there raises the conflict; without it,
 * the write goes over whatever is on disk. True when the original was rewritten.
 */
export async function writeDraft(
  deps: WriteDeps,
  tabId: string,
  checked: boolean,
): Promise<boolean> {
  const { inputDir, codepageFor, notify, workbenchRef, workbenchDispatch, projectDispatch } = deps;
  const document = openDocument(tabId);
  const draft = unsavedText(workbenchRef.current, tabId);
  if (inputDir === null || document === null || draft === null) {
    return false;
  }
  let result: SaveResult;
  try {
    result = await api().save({
      baseDir: inputDir,
      path: document.path,
      editedText: draft,
      codepage: codepageFor(document.path),
      copybookPaths: [...deps.copybookPaths],
      expectedStamp: checked ? (document.stamp ?? undefined) : undefined,
    });
  } catch (error: unknown) {
    notify(text.save.failed(document.path, errorMessage(error)), true);
    return false;
  }
  if (result.stale === true) {
    deps.setConflict({ tabId, path: document.path, draft, diskText: null });
    return false;
  }
  const assetType = deps.inventory.find((item) => item.path === document.path)?.type ?? "";
  const outcome = saveOutcomeOf(document.path, assetType, result);
  if (outcome.kind === "failed") {
    // The engine refused the write, so the original is untouched and the draft stays.
    notify(outcome.message, true);
    return false;
  }
  // The disk holds the draft by now, written or found there. A stamp that cannot be read leaves
  // the tab's stamp unknown: the next save then skips the staleness check once and takes a fresh
  // stamp after its write. The rest of what a save sets off still follows.
  const stamp = await api()
    .stat({ baseDir: inputDir, path: document.path })
    .catch(() => null);
  // A tab closed during the save holds nothing more: its decode and its draft are gone, and
  // recording either again would bring the old text back when the file is reopened.
  if (workbenchRef.current.tabs.some((tab) => tab.id === tabId)) {
    rememberStamp(tabId, stamp, draft);
    // What the editor holds now is a draft wherever it differs from what was written: text typed
    // during the write, an undo back to the text held before it included.
    const held =
      existingModel(tabId)?.getValue() ?? draftOf(workbenchRef.current, tabId) ?? document.text;
    workbenchDispatch({ type: "SET_DRAFT", id: tabId, draft: held === draft ? null : held });
  }
  if (outcome.kind === "unchanged") {
    return true;
  }
  projectDispatch({
    type: "SET_SAVE_FINDINGS",
    path: document.path,
    findings: outcome.diagnostics,
  });
  projectDispatch({ type: "SOURCE_SAVED", path: document.path });
  if (outcome.message !== null) {
    notify(outcome.message);
  }
  return true;
}

/** Saves every dirty tab one after another; the first tab left unsaved stops the run. */
export async function saveEvery(
  workbenchRef: MutableRefObject<WorkbenchState>,
  save: (tabId: string) => Promise<boolean>,
  notify: (message: string, failed?: boolean) => void,
): Promise<void> {
  const pending = dirtySourceTabs(workbenchRef.current);
  for (const [index, tabId] of pending.entries()) {
    if (!stillUnsaved(workbenchRef.current, tabId)) {
      continue;
    }
    if (!(await save(tabId)) && stillUnsaved(workbenchRef.current, tabId)) {
      // The run stops here, so say how much of the work is still unwritten.
      const remain = pending
        .slice(index)
        .filter((each) => stillUnsaved(workbenchRef.current, each)).length;
      notify(text.save.unsavedRemain(remain), true);
      return;
    }
  }
}

/** Throws a tab's edits away and takes the file as it stands on disk. */
export async function reloadTab(
  deps: SaveDeps,
  workbenchDispatch: Dispatch<WorkbenchAction>,
  tabId: string,
): Promise<void> {
  const { inputDir, dbPath, codepageFor, notify } = deps;
  const document = openDocument(tabId);
  if (inputDir === null || document === null) {
    return;
  }
  let result: DecodeResult;
  try {
    result = await api().decode({
      baseDir: inputDir,
      path: document.path,
      codepage: codepageFor(document.path),
      db: dbPath ?? undefined,
    });
  } catch (error: unknown) {
    // The tab keeps its text and its draft; nothing was read to replace them with.
    notify(errorMessage(error), true);
    return;
  }
  if (result.error !== "") {
    notify(result.error, true);
    return;
  }
  rememberDocument(tabId, document.path, result);
  resetModel(tabId, result.text);
  // The editor visibly takes the file as it now stands; a notification would only repeat it.
  workbenchDispatch({ type: "SET_DRAFT", id: tabId, draft: null });
}

/** Reads the conflicting file as it now stands, so the dialog can show the difference. */
export function fetchDiskText(
  deps: SaveDeps & { readonly inputDir: string },
  path: string,
  setDiskText: (text: string) => void,
): void {
  const { inputDir, dbPath, codepageFor, notify } = deps;
  // The stamp has changed, so the decode cache misses and this reads the file as it now stands.
  api()
    .decode({
      baseDir: inputDir,
      path,
      codepage: codepageFor(path),
      db: dbPath ?? undefined,
    })
    .then((result) => {
      // A decode that failed resolves with an empty text; showing it would present the file as
      // empty and invite an overwrite of something the user never saw.
      if (result.error !== "") {
        notify(result.error, true);
        return;
      }
      setDiskText(result.text);
    })
    .catch((error: unknown) => notify(errorMessage(error), true));
}
