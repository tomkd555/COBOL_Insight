import type { EditorStatus } from "../../state/editorStatusStore";
import { type WorkbenchState, draftOf } from "../../state/workbenchStore";
import type { Load } from "./SourceEditor";
import { useEffect } from "react";
import type * as monacoApi from "monaco-editor/editor/editor.api";
import { boundariesOf, type EditorCodepage } from "../../model/columns";
import { existingModel, modelFor } from "../../vendor/monacoModels";
import { setOutlineCodepage } from "./cobolFolding";
import { useCopyZones } from "./copyZones";

/** Points the editor at the tab's model, and draws the COPY expansions under it. */
export function useEditorModel({
  editorRef,
  load,
  tabId,
  activeTabRef,
  refreshOutline,
  setStatus,
  current,
  codepage,
  languageId,
  workbench,
  cobol,
  setBoundaries,
  path,
}: {
  editorRef: React.RefObject<monacoApi.editor.IStandaloneCodeEditor | null>;
  load: Load;
  tabId: string;
  activeTabRef: React.RefObject<string>;
  refreshOutline: () => void;
  setStatus: React.Dispatch<React.SetStateAction<EditorStatus | null>>;
  current: React.RefObject<{ codepage: string; detected: boolean; editor: EditorCodepage; }>;
  codepage: EditorCodepage;
  languageId: string;
  workbench: WorkbenchState;
  cobol: boolean;
  setBoundaries: React.Dispatch<React.SetStateAction<readonly (readonly [number, number, number, number])[]>>;
  path: string;
}): void {
/* ---------------------------------------------------------------- the model */

useEffect(() => {
  const editor = editorRef.current;
  if (editor === null) {
    return;
  }
  if (load.status !== "ready" || load.tabId !== tabId) {
    // Nothing to show for this tab: it is still being decoded, or its decode failed, or the
    // result on hand belongs to the tab that was here a moment ago. Another tab's model must not
    // stay under this tab's heading, where it would take this tab's markers and this tab's edits;
    // nor may its caret and codepage stay in the status bar under this tab's name.
    if (activeTabRef.current !== tabId) {
      activeTabRef.current = "";
      editor.setModel(null);
      refreshOutline();
    }
    setStatus(null);
    return;
  }
  // The listeners read this; it is set before the model moves, so no keystroke sees the pair
  // half-swapped.
  current.current = {
    codepage: load.result.codepage,
    detected: load.result.detected,
    editor: codepage,
  };
  const fresh = existingModel(tabId) === null;
  const model = modelFor(tabId, load.result.text, languageId);
  if (!fresh && model.getValue() !== load.result.text && draftOf(workbench, tabId) === null) {
    // The file was re-decoded (a different codepage) and nothing was edited: take the new text.
    model.setValue(load.result.text);
  }
  activeTabRef.current = tabId;
  setOutlineCodepage(model, codepage);
  editor.updateOptions({ folding: cobol });
  editor.setModel(model);
  refreshOutline();
  setBoundaries(
    fresh
      ? load.result.lines.map((each) => each.boundaries)
      : model.getLinesContent().map((each) => boundariesOf(each, codepage)),
  );
  setStatus({
    line: editor.getPosition()?.lineNumber ?? 1,
    column: editor.getPosition()?.column ?? 1,
    codepage: load.result.codepage,
    detected: load.result.detected,
  });
  // `workbench` is deliberately left out: a draft change must not reload the model under the caret.
}, [load, tabId, languageId, cobol, codepage, setStatus, refreshOutline]);

/* ---------------------------------------------------------------- COPY expansion */

// Declared after the model effect so that a tab switch has swapped the model before the zones of
// the previous asset are taken down and the new one's are drawn.
useCopyZones(editorRef, path, load.status === "ready");
}
