import { type SaveConflict, type SourceSave, useSourceSave } from "./state/useSourceSave";
import {
  type WorkbenchAction,
  type WorkbenchState,
  PANEL_LIMITS,
  SIDE_LIMITS,
  WorkbenchProvider,
  useWorkbench,
  useWorkbenchDispatch,
} from "./state/workbenchStore";
import { useCallback, useRef, useState, type CSSProperties, type ReactElement } from "react";
import { text } from "./i18n/text";
import { ProjectProvider, useProject } from "./state/projectStore";
import { SettingsProvider } from "./state/settingsStore";
import { RulesProvider } from "./state/rulesStore";
import { EditorStatusProvider } from "./state/editorStatusStore";
import { useShellStartup } from "./state/useShellStartup";
import { useTheme } from "./state/useTheme";
import { useAnalysis } from "./state/useAnalysis";
import { useKeyboardChords } from "./useKeyboardChords";
import { useShellActions } from "./useShellActions";
import { useShellCommands } from "./useShellCommands";
import { languageIdFor } from "./vendor/monarch";
import { ActivityBar } from "./shell/ActivityBar";
import { SideBar } from "./shell/SideBar";
import { EditorGroup } from "./shell/EditorGroup";
import { Panel } from "./shell/Panel";
import { StatusBar } from "./shell/StatusBar";
import { TitleBar } from "./shell/TitleBar";
import { CommandPalette } from "./shell/CommandPalette";
import { DiffView } from "./editors/diff/DiffView";
import { SplitHandle } from "./ui/SplitHandle";
import { Modal } from "./ui/Modal";
import { ErrorBoundary } from "./ui/ErrorBoundary";
import { Toast, type ToastMessage } from "./ui/Toast";

/** The shell proper. It sits inside the providers so it can read and write every store. */
function Shell(): ReactElement {
  const project = useProject();
  const workbench = useWorkbench();
  const workbenchDispatch = useWorkbenchDispatch();

  const [paletteOpen, setPaletteOpen] = useState(false);
  const [pendingClose, setPendingClose] = useState<string | null>(null);
  const [toasts, setToasts] = useState<readonly ToastMessage[]>([]);
  const toastId = useRef(0);

  const notify = useCallback((message: string, failed = false): void => {
    toastId.current += 1;
    const entry = { id: toastId.current, text: message, failed };
    setToasts((current) => [...current, entry]);
  }, []);

  const dismissToast = useCallback((id: number): void => {
    setToasts((current) => current.filter((message) => message.id !== id));
  }, []);

  const { persistPaneSizes } = useShellStartup(notify);
  useTheme();
  const analysis = useAnalysis(notify);
  const sourceSave = useSourceSave(notify);
  const { runAnalysis, runAnalysisAll, selectFolder, openAsset, showFix, closeTab } = useShellActions({ workbenchDispatch, project, notify, workbench, analysis, sourceSave });
  const { cancelAnalysis, requestCloseTab, commands } = useShellCommands({ analysis, project, sourceSave, notify, workbench, closeTab, setPendingClose, workbenchDispatch, selectFolder, runAnalysis, runAnalysisAll });
  useKeyboardChords({ commands, setPaletteOpen });

  const commitSize = useCallback((): void => {
    persistPaneSizes();
  }, [persistPaneSizes]);

  const conflict = sourceSave.conflict;

  /**
   * Where the focus goes as a dialog closes when the control that opened it is gone (the command
   * palette, say): the header of the tab in front, read as the dialog closes.
   */
  const activeTabRef = useRef(workbench.activeTabId);
  activeTabRef.current = workbench.activeTabId;
  const activeTabFocus = useCallback((): HTMLElement | null => {
    const id = activeTabRef.current;
    return id === null ? null : document.getElementById(`tabheader-${id}`);
  }, []);

  return (
    <div
      className="ci-shell"
      // What the toasts stack above, so they never cover the panel (styles/overlays.css).
      style={
        {
          "--ci-panel-open-height": workbench.panelVisible
            ? `min(${workbench.panelHeight}px, var(--ci-panel-cap))`
            : "0px",
        } as CSSProperties
      }
    >
      <TitleBar
        onRun={runAnalysis}
        onRunAll={runAnalysisAll}
        target={workbench.selection}
        onCancel={cancelAnalysis}
        onSelectFolder={selectFolder}
      />
      <ShellBody workbench={workbench} openAsset={openAsset} notify={notify} workbenchDispatch={workbenchDispatch} commitSize={commitSize} requestCloseTab={requestCloseTab} selectFolder={selectFolder} runAnalysisAll={runAnalysisAll} showFix={showFix} />
      <StatusBar />

      {paletteOpen ? (
        <CommandPalette commands={commands} onClose={() => setPaletteOpen(false)} />
      ) : null}

      {pendingClose === null ? null : (
        <ConfirmDiscardModal setPendingClose={setPendingClose} activeTabFocus={activeTabFocus} pendingClose={pendingClose} sourceSave={sourceSave} closeTab={closeTab} />
      )}

      {conflict === null ? null : (
        <SaveConflictModal conflict={conflict} sourceSave={sourceSave} activeTabFocus={activeTabFocus} />
      )}

      <Toast messages={toasts} onDismiss={dismissToast} />
    </div>
  );
}

/** The application root: the stores wrapped around the shell. */
export function App(): ReactElement {
  return (
    <SettingsProvider>
      <ProjectProvider>
        <RulesProvider>
          <WorkbenchProvider>
            <EditorStatusProvider>
              <Shell />
            </EditorStatusProvider>
          </WorkbenchProvider>
        </RulesProvider>
      </ProjectProvider>
    </SettingsProvider>
  );
}

/** The question a save asks when the original changed underneath, with the difference once fetched. */
function SaveConflictModal({
  conflict,
  sourceSave,
  activeTabFocus,
}: {
  conflict: SaveConflict;
  sourceSave: SourceSave;
  activeTabFocus: () => HTMLElement | null;
}): ReactElement {
  return (
    <Modal
      title={text.save.conflictTitle}
      testId="save-conflict"
      wide={conflict.diskText !== null}
      onDismiss={sourceSave.dismissConflict}
      fallbackFocus={activeTabFocus}
      actions={
        // Safest first, destructive late, cancel last: nothing terminal sits under the cursor.
        <>
          <button
            type="button"
            className="ci-button ci-button--primary"
            onClick={sourceSave.showConflictDiff}
            data-testid="save-conflict-diff"
          >
            {text.save.showDiff}
          </button>
          <button
            type="button"
            className="ci-button ci-button--danger-quiet"
            onClick={() => {
              const id = conflict.tabId;
              sourceSave.dismissConflict();
              void sourceSave.reload(id);
            }}
            data-testid="save-conflict-reload"
          >
            {text.save.reload}
          </button>
          <button
            type="button"
            className="ci-button ci-button--danger-quiet"
            onClick={sourceSave.overwrite}
            data-testid="save-conflict-overwrite"
          >
            {text.save.overwrite}
          </button>
          <button
            type="button"
            className="ci-button"
            onClick={sourceSave.dismissConflict}
            data-testid="save-conflict-cancel"
          >
            {text.save.conflictCancel}
          </button>
        </>
      }
    >
      <p>{text.save.conflictBody(conflict.path)}</p>
      {conflict.diskText === null ? null : (
        <div className="ci-modal__diff">
          {/* A diff that fails to draw stays inside this box, and the actions above still answer. */}
          <ErrorBoundary resetKey={conflict.tabId} message={text.editor.viewFailed}>
            <DiffView
              original={conflict.diskText}
              modified={conflict.draft}
              languageId={languageIdFor(conflict.path)}
              ariaLabel={text.save.compareLabel}
            />
          </ErrorBoundary>
        </div>
      )}
    </Modal>
  );
}

/** The question closing a tab with unsaved edits asks. */
function ConfirmDiscardModal({
  setPendingClose,
  activeTabFocus,
  pendingClose,
  sourceSave,
  closeTab,
}: {
  setPendingClose: React.Dispatch<React.SetStateAction<string | null>>;
  activeTabFocus: () => HTMLElement | null;
  pendingClose: string;
  sourceSave: SourceSave;
  closeTab: (id: string) => void;
}): ReactElement {
  return (
    <Modal
      title={text.modal.confirmDiscardTitle}
      testId="confirm-discard"
      onDismiss={() => setPendingClose(null)}
      fallbackFocus={activeTabFocus}
      actions={
        <>
          <button
            type="button"
            className="ci-button"
            onClick={() => {
              const id = pendingClose;
              setPendingClose(null);
              // Only a written file closes its tab. A conflict or a failed write leaves the
              // edit where it is, and closing then would be the one way to lose it.
              void sourceSave.save(id).then((saved) => {
                if (saved) {
                  closeTab(id);
                }
              });
            }}
            data-testid="confirm-discard-save"
          >
            {text.modal.saveAndClose}
          </button>
          <button
            type="button"
            className="ci-button ci-button--danger"
            onClick={() => {
              closeTab(pendingClose);
              setPendingClose(null);
            }}
            data-testid="confirm-discard-yes"
          >
            {text.modal.discard}
          </button>
          <button
            type="button"
            className="ci-button"
            onClick={() => setPendingClose(null)}
            data-testid="confirm-discard-no"
          >
            {text.modal.keep}
          </button>
        </>
      }
    />
  );
}

/** The activity bar, the side bar, the editors and the panel, with the handles between them. */
function ShellBody({
  workbench,
  openAsset,
  notify,
  workbenchDispatch,
  commitSize,
  requestCloseTab,
  selectFolder,
  runAnalysisAll,
  showFix,
}: {
  workbench: WorkbenchState;
  openAsset: (path: string, line: number | null) => void;
  notify: (message: string, failed?: boolean) => void;
  workbenchDispatch: React.Dispatch<WorkbenchAction>;
  commitSize: () => void;
  requestCloseTab: (id: string) => void;
  selectFolder: () => void;
  runAnalysisAll: () => void;
  showFix: (path: string) => void;
}): ReactElement {
  return (
    <div className="ci-shell__body">
      <ActivityBar />
      {workbench.sideVisible ? (
        <>
          <div className="ci-shell__side" style={{ width: `${workbench.sideWidth}px` }}>
            <SideBar onOpenAsset={openAsset} notify={notify} />
          </div>
          <SplitHandle
            size={workbench.sideWidth}
            min={SIDE_LIMITS.min}
            oppositeMin={SIDE_LIMITS.oppositeMin}
            side="before"
            ariaLabel={text.sideBar.resize}
            onSizeChange={(width) => workbenchDispatch({ type: "SET_SIDE_WIDTH", width })}
            onCommit={commitSize}
          />
        </>
      ) : null}
      <div className="ci-shell__main">
        <EditorGroup
          onRequestClose={requestCloseTab}
          onSelectFolder={selectFolder}
          onRunAll={runAnalysisAll}
          notify={notify}
          onShowFix={showFix}
        />
        {workbench.panelVisible ? (
          <>
            <SplitHandle
              size={workbench.panelHeight}
              min={PANEL_LIMITS.min}
              oppositeMin={PANEL_LIMITS.oppositeMin}
              orientation="horizontal"
              ariaLabel={text.panel.resize}
              onSizeChange={(height) => workbenchDispatch({ type: "SET_PANEL_HEIGHT", height })}
              onCommit={commitSize}
            />
            <div
              className="ci-shell__panel"
              style={{ height: `min(${workbench.panelHeight}px, var(--ci-panel-cap))` }}
            >
              <Panel onOpenAsset={openAsset} onShowFix={showFix} onRunAll={runAnalysisAll} />
            </div>
          </>
        ) : null}
      </div>
    </div>
  );
}
