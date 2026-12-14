import type { EditorStatus } from "../../state/editorStatusStore";
import type { WorkbenchAction } from "../../state/workbenchStore";
import { useEffect } from "react";
import type * as monacoApi from "monaco-editor/editor/editor.api";
import { text } from "../../i18n/text";
import { openDocument } from "../../model/openDocuments";
import { resolveAt } from "../../model/cobolOutline";
import { RECORD_COLUMNS, RULER_COLUMNS, boundariesOf, type EditorCodepage } from "../../model/columns";
import { monacoEditor } from "../../vendor/monacoEditor";
import { registerLanguages } from "../../vendor/monacoLanguages";
import { CODE_FONT, languageIdFor } from "../../vendor/monarch";
import { outlineOf, registerCobolFolding } from "./cobolFolding";
import { registerQuickFix } from "./quickFix";

/** How long the text rests after an edit before the outline and the references are read again. */
const OUTLINE_DELAY_MS = 300;

/** Creates the Monaco editor once, with its listeners, actions and decorations. */
export function useMonacoEditor({
  containerRef,
  editorRef,
  areasRef,
  glyphsRef,
  refsRef,
  setCodeWidth,
  scaleRef,
  cobolRef,
  activeTabRef,
  workbenchDispatch,
  setNamePresses,
  setStatus,
  current,
  setBoundaries,
  outlineTimer,
  refreshOutline,
}: {
  containerRef: React.RefObject<HTMLDivElement | null>;
  editorRef: React.RefObject<monacoApi.editor.IStandaloneCodeEditor | null>;
  areasRef: React.RefObject<monacoApi.editor.IEditorDecorationsCollection | null>;
  glyphsRef: React.RefObject<monacoApi.editor.IEditorDecorationsCollection | null>;
  refsRef: React.RefObject<monacoApi.editor.IEditorDecorationsCollection | null>;
  setCodeWidth: React.Dispatch<React.SetStateAction<number | null>>;
  scaleRef: React.RefObject<HTMLSpanElement | null>;
  cobolRef: React.RefObject<boolean>;
  activeTabRef: React.RefObject<string>;
  workbenchDispatch: React.Dispatch<WorkbenchAction>;
  setNamePresses: React.Dispatch<React.SetStateAction<number>>;
  setStatus: React.Dispatch<React.SetStateAction<EditorStatus | null>>;
  current: React.RefObject<{ codepage: string; detected: boolean; editor: EditorCodepage; }>;
  setBoundaries: React.Dispatch<React.SetStateAction<readonly (readonly [number, number, number, number])[]>>;
  outlineTimer: React.RefObject<number | null>;
  refreshOutline: () => void;
}): void {
/* ---------------------------------------------------------------- the editor */

useEffect(() => {
  const container = containerRef.current;
  if (container === null) {
    return;
  }
  const monaco = monacoEditor();
  registerLanguages(monaco);
  registerQuickFix(monaco);
  registerCobolFolding(monaco);
  const editor = monaco.editor.create(container, {
    value: "",
    language: languageIdFor(""),
    ...CODE_FONT,
    automaticLayout: true,
    minimap: { enabled: false },
    // Five digits (99,999 lines) so the body's left edge does not move between assets.
    lineNumbersMinChars: 5,
    // The end of the sequence area, of the indicator, of area A, of the body, and of the record.
    rulers: [...RULER_COLUMNS],
    // The caret line is marked here as it is in the transpile view: this is the surface being
    // edited, and it was the one without it.
    renderLineHighlight: "line",
    scrollBeyondLastLine: false,
    wordWrap: "off",
    renderWhitespace: "none",
    occurrencesHighlight: "off",
    // Turned on for COBOL when its model is set: the folding ranges are read from its structure.
    folding: false,
    glyphMargin: true,
    contextmenu: false,
    ariaLabel: text.sourceView.editor,
  });
  editorRef.current = editor;
  areasRef.current = editor.createDecorationsCollection([]);
  glyphsRef.current = editor.createDecorationsCollection([]);
  refsRef.current = editor.createDecorationsCollection([]);

  // The code column is as wide as the gutter and 80 columns of the code face, whatever the gutter
  // holds; the scale above it starts where the code does and scrolls with it.
  const measure = (): void => {
    const layout = editor.getLayoutInfo();
    const cell = editor.getOption(monaco.editor.EditorOption.fontInfo).typicalHalfwidthCharacterWidth;
    // Two pixels are what Monaco keeps for the caret at the end of the last column.
    setCodeWidth(
      Math.ceil(layout.contentLeft + RECORD_COLUMNS * cell + 2 + layout.verticalScrollbarWidth),
    );
    if (scaleRef.current !== null) {
      scaleRef.current.style.transform = `translateX(${layout.contentLeft - editor.getScrollLeft()}px)`;
    }
  };
  measure();
  const laidOut = editor.onDidLayoutChange(measure);
  const configured = editor.onDidChangeConfiguration(measure);
  const scrolled = editor.onDidScrollChange((event) => {
    if (event.scrollLeftChanged) {
      measure();
    }
  });

  // Pressing a section or paragraph name shows its text in the pane; the editor stays where it is.
  const showParagraphAt = (position: monacoApi.IPosition | null): void => {
    const model = editor.getModel();
    if (model === null || position === null || !cobolRef.current || activeTabRef.current === "") {
      return;
    }
    const key = resolveAt(outlineOf(model), position.lineNumber, position.column);
    if (key !== null) {
      workbenchDispatch({ type: "SET_PARAGRAPH", id: activeTabRef.current, shown: key });
      setNamePresses((count) => count + 1);
    }
  };
  const pressed = editor.onMouseUp((event) => {
    const selection = editor.getSelection();
    if (
      event.target.type === monaco.editor.MouseTargetType.CONTENT_TEXT &&
      event.event.leftButton &&
      (selection === null || selection.isEmpty())
    ) {
      showParagraphAt(event.target.position);
    }
  });
  const showAction = editor.addAction({
    id: "cobolInsight.showParagraph",
    label: text.sourceView.peekCommand,
    keybindings: [monaco.KeyMod.Alt | monaco.KeyCode.F12],
    run: () => showParagraphAt(editor.getPosition()),
  });

  const cursor = editor.onDidChangeCursorPosition((event) => {
    setStatus({
      line: event.position.lineNumber,
      column: event.position.column,
      codepage: current.current.codepage,
      detected: current.current.detected,
    });
  });
  const content = editor.onDidChangeModelContent(() => {
    const id = activeTabRef.current;
    if (id === "") {
      return;
    }
    const value = editor.getValue();
    const model = editor.getModel();
    const lines = model === null ? value.split("\n") : model.getLinesContent();
    setBoundaries(lines.map((each) => boundariesOf(each, current.current.editor)));
    // The draft map is both the unsaved text and the dirty flag; text equal to the file as it now
    // stands — as decoded, or as last written — counts as unchanged.
    workbenchDispatch({
      type: "SET_DRAFT",
      id,
      draft: value === openDocument(id)?.text ? null : value,
    });
    // The outline is read once the typing rests: its line numbers are stale in between, and
    // reading it on every keystroke would redraw the pane under the user's hands.
    if (outlineTimer.current !== null) {
      window.clearTimeout(outlineTimer.current);
    }
    outlineTimer.current = window.setTimeout(refreshOutline, OUTLINE_DELAY_MS);
  });

  return () => {
    cursor.dispose();
    content.dispose();
    laidOut.dispose();
    configured.dispose();
    scrolled.dispose();
    pressed.dispose();
    showAction.dispose();
    if (outlineTimer.current !== null) {
      window.clearTimeout(outlineTimer.current);
      outlineTimer.current = null;
    }
    areasRef.current = null;
    glyphsRef.current = null;
    refsRef.current = null;
    editorRef.current = null;
    // The models outlive the editor: they belong to the tabs.
    editor.setModel(null);
    editor.dispose();
    setStatus(null);
  };
  // The editor is created once. Everything that changes afterwards is applied by the effects below.
}, [setStatus, workbenchDispatch, refreshOutline]);
}
