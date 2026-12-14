import type { Load } from "./SourceEditor";
import { useEffect } from "react";
import type * as monacoApi from "monaco-editor/editor/editor.api";
import { areaRanges, type EditorCodepage } from "../../model/columns";
import { monacoEditor } from "../../vendor/monacoEditor";

/** Keeps the editor read-only until the text is read, reveals the asked line, and paints the COBOL areas. */
export function useEditorView({
  editorRef,
  editable,
  line,
  load,
  tabId,
  areasRef,
  boundaries,
  codepage,
}: {
  editorRef: React.RefObject<monacoApi.editor.IStandaloneCodeEditor | null>;
  editable: boolean;
  line: number | null;
  load: Load;
  tabId: string;
  areasRef: React.RefObject<monacoApi.editor.IEditorDecorationsCollection | null>;
  boundaries: readonly (readonly [number, number, number, number])[];
  codepage: EditorCodepage;
}): { modelText: string } {
/* ---------------------------------------------------------------- read-only, reveal */

useEffect(() => {
  editorRef.current?.updateOptions({ readOnly: !editable, domReadOnly: !editable });
}, [editable]);

useEffect(() => {
  if (line !== null && load.status === "ready") {
    // The caret first: a line inside a folded block is unfolded for the caret, then brought into view.
    editorRef.current?.setPosition({ lineNumber: line, column: 1 });
    editorRef.current?.revealLineInCenter(line);
  }
}, [line, load.status, tabId]);

/* ---------------------------------------------------------------- decorations */

const modelText = load.status === "ready" ? load.result.text : "";

useEffect(() => {
  const editor = editorRef.current;
  const model = editor?.getModel() ?? null;
  if (editor === null || model === null || areasRef.current === null) {
    return;
  }
  const monaco = monacoEditor();
  const lines = model.getLinesContent();
  areasRef.current.set(
    areaRanges(lines, boundaries, codepage).map((range) => ({
      range: new monaco.Range(range.line, range.startColumn, range.line, range.endColumn),
      // The text carries the area's classes; the band behind it is a box of its own in the layer
      // the selection is drawn in, so the text's ground stays the editor's.
      options: {
        inlineClassName: range.className,
        className: range.className
          .split(" ")
          .map((each) => `${each}-band`)
          .join(" "),
      },
    })),
  );
}, [boundaries, codepage, modelText, tabId]);
  return { modelText };
}
