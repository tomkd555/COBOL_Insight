import {
  type WorkbenchState,
  paragraphChoiceOf,
  sourceTab,
  sourceTabId,
  useWorkbench,
  useWorkbenchDispatch,
} from "../../state/workbenchStore";
import {
  useCallback,
  useEffect,
  useRef,
  useState,
  type CSSProperties,
  type ReactElement,
} from "react";
import type * as monacoApi from "monaco-editor/editor/editor.api";
import type { DecodeResult } from "../../../../shared/ipc";
import { text } from "../../i18n/text";
import { useProject } from "../../state/projectStore";
import { useSettings } from "../../state/settingsStore";
import { useSetEditorStatus } from "../../state/editorStatusStore";
import { type CobolOutline } from "../../model/cobolOutline";
import {
  COLS_LINE,
  editorCodepageOf,
  type EditorCodepage,
} from "../../model/columns";
import { monacoEditor } from "../../vendor/monacoEditor";
import { LANGUAGE_ID, languageIdFor } from "../../vendor/monarch";
import { outlineOf } from "./cobolFolding";
import { useEditorModel } from "./useEditorModel";
import { useEditorView } from "./useEditorView";
import { useMonacoEditor } from "./useMonacoEditor";
import { usePaneWidth } from "./usePaneWidth";
import { useSourceDecode } from "./useSourceDecode";
import { useSourceMarkers } from "./useSourceMarkers";
import { ParagraphPane } from "./ParagraphPane";
import { setQuickFixTarget } from "./quickFix";

/** The least width, in pixels, the pane beside the code is drawn at. Under it the code takes the row. */
const PANE_MIN_WIDTH = 300;


/** The languages laid out in fixed columns, which the column scale is drawn for. */
const SCALED_LANGUAGES: ReadonlySet<string> = new Set([
  LANGUAGE_ID.cobol,
  LANGUAGE_ID.jcl,
  LANGUAGE_ID.bms,
  LANGUAGE_ID.easytrieve,
  LANGUAGE_ID.ims,
]);

export interface SourceEditorProps {
  /** The asset's path, relative to the asset folder. */
  path: string;
  /** The line to reveal on opening, or null. */
  line: number | null;
  /** Opens the fix diff for one asset. Reached from the quick fix on a finding that has one. */
  onShowFix: (path: string) => void;
}

/**
 * How the decode of one tab stands. The tab it belongs to is part of it: this element stays mounted
 * across a tab switch, so between the switch and the decode effect the state still holds the result
 * of the tab that was here a moment ago — and a result carrying no tab would be taken for the new
 * one's, long enough to put one asset's text into another's model.
 */
export type Load =
  | { status: "loading"; tabId: string }
  | { status: "ready"; tabId: string; result: DecodeResult }
  | { status: "error"; tabId: string; message: string };

/**
 * The source view for one asset.
 *
 * Decoding belongs to the engine: Node has no EBCDIC converter, so the renderer receives text rather
 * than bytes, together with the byte-column boundaries of every line. The boundaries are what the
 * area decorations are drawn from; while the text is being edited they are recomputed locally
 * (model/columns), because asking the engine after every keystroke is impractical.
 *
 * One editor serves the whole group. The editor group renders this same element for every source
 * tab, so React keeps it mounted across a switch and only the model changes — which is what lets the
 * undo stack and an unsaved edit survive the switch.
 *
 * The COPY expansions scan recorded are drawn between the lines as view zones (editors/source
 * copyZones); the translation of the same asset is its own tab (editors/transpile), because lining
 * two languages up needs the width of the whole editor area.
 */
export function SourceEditor({ path, line, onShowFix }: SourceEditorProps): ReactElement {
  const project = useProject();
  const settings = useSettings();
  const workbench = useWorkbench();
  const workbenchDispatch = useWorkbenchDispatch();
  const setStatus = useSetEditorStatus();

  const [load, setLoad] = useState<Load>({ status: "loading", tabId: sourceTabId(path) });
  const containerRef = useRef<HTMLDivElement | null>(null);
  const editorRef = useRef<monacoApi.editor.IStandaloneCodeEditor | null>(null);
  const areasRef = useRef<monacoApi.editor.IEditorDecorationsCollection | null>(null);
  const glyphsRef = useRef<monacoApi.editor.IEditorDecorationsCollection | null>(null);
  /** The tab whose model the editor currently shows, so a content change is attributed correctly. */
  const activeTabRef = useRef<string>("");
  /** How the geometry stands right now: the engine's at open, recomputed locally after an edit. */
  const [boundaries, setBoundaries] = useState<readonly (readonly [number, number, number, number])[]>([]);

  const bodyRef = useRef<HTMLDivElement | null>(null);
  const scaleRef = useRef<HTMLSpanElement | null>(null);
  const refsRef = useRef<monacoApi.editor.IEditorDecorationsCollection | null>(null);
  const outlineTimer = useRef<number | null>(null);
  /** Whether the model on screen is fixed-format COBOL, for the listeners registered once. */
  const cobolRef = useRef(false);
  /** The outline of the text on screen; null for every language except COBOL. */
  const [held, setOutline] = useState<{ tabId: string; outline: CobolOutline } | null>(null);
  /** The width that holds the gutter and 80 columns of code, once the editor has measured its font. */
  const [codeWidth, setCodeWidth] = useState<number | null>(null);
  const [bodyWidth, setBodyWidth] = useState(0);
  /** Counts the names pressed in the code, so the pane's list moves its Tab stop for each press. */
  const [namePresses, setNamePresses] = useState(0);

  const tabId = sourceTabId(path);
  // What was read for another tab is that tab's: the pane waits for this one's.
  const outline = held !== null && held.tabId === tabId ? held.outline : null;
  const tabIdRef = useRef(tabId);
  tabIdRef.current = tabId;
  /** The drafts as they stand when a decode answers; the decode effect does not run on a keystroke. */
  const workbenchRef = useRef(workbench);
  workbenchRef.current = workbench;
  const baseDir = project.inputDir;
  const dbPath = project.dbPath;
  const rawOverride = project.codepageOverrides[path] ?? "";
  const requested = rawOverride === "" ? settings.defaultEncoding : rawOverride;

  const codepage: EditorCodepage = editorCodepageOf(
    load.status === "ready" ? load.result.codepage : requested,
  );
  const languageId = languageIdFor(path);
  const editable = load.status === "ready";
  const cobol = languageId === LANGUAGE_ID.cobol;
  cobolRef.current = cobol;

  /**
   * Reads the outline of the model on screen and marks the places it names a section or paragraph.
   * Called when the model changes and, after a pause, when its text does.
   */
  const refreshOutline = useCallback((): void => {
    const editor = editorRef.current;
    const model = editor?.getModel() ?? null;
    if (editor === null || model === null || !cobolRef.current) {
      setOutline(null);
      refsRef.current?.set([]);
      return;
    }
    const monaco = monacoEditor();
    const next = outlineOf(model);
    setOutline({ tabId: tabIdRef.current, outline: next });
    refsRef.current?.set(
      next.refs.map((ref) => ({
        range: new monaco.Range(ref.line, ref.startColumn, ref.line, ref.endColumn),
        options: {
          inlineClassName: "ci-code__ref",
          stickiness: monaco.editor.TrackedRangeStickiness.NeverGrowsWhenTypingAtEdges,
        },
      })),
    );
  }, []);
  const { current } = useSourceDecode({ baseDir, setLoad, tabId, path, requested, dbPath, workbenchRef, codepage });
  useMonacoEditor({ containerRef, editorRef, areasRef, glyphsRef, refsRef, setCodeWidth, scaleRef, cobolRef, activeTabRef, workbenchDispatch, setNamePresses, setStatus, current, setBoundaries, outlineTimer, refreshOutline });
  useEditorModel({ editorRef, load, tabId, activeTabRef, refreshOutline, setStatus, current, codepage, languageId, workbench, cobol, setBoundaries, path });
  const { modelText } = useEditorView({ editorRef, editable, line, load, tabId, areasRef, boundaries, codepage });
  useSourceMarkers({ project, path, editorRef, glyphsRef, tabId, modelText, codepage, boundaries });

  /* ---------------------------------------------------------------- the quick fix */

  useEffect(() => {
    const fixable = new Set(
      project.rules.entries.filter((rule) => rule.hasFix).map((rule) => rule.id),
    );
    setQuickFixTarget(fixable, () => onShowFix(path));
  }, [project.rules, path, onShowFix]);
  usePaneWidth({ bodyRef, setBodyWidth });

  // The pane takes what the 80 columns leave. Where that is too little to read, the code keeps the row.
  const paneShown =
    cobol &&
    load.status === "ready" &&
    codeWidth !== null &&
    bodyWidth - codeWidth >= PANE_MIN_WIDTH;

  const chooseParagraph = useCallback(
    (next: { root?: string | null; shown?: string | null }): void => {
      workbenchDispatch({ type: "SET_PARAGRAPH", id: tabId, ...next });
    },
    [workbenchDispatch, tabId],
  );

  const revealLine = useCallback((target: number): void => {
    const editor = editorRef.current;
    if (editor === null) {
      return;
    }
    editor.setPosition({ lineNumber: target, column: 1 });
    editor.revealLineInCenter(target);
    editor.focus();
  }, []);

  const openAsset = useCallback(
    (asset: string): void => {
      workbenchDispatch({ type: "OPEN_TAB", tab: sourceTab(asset) });
    },
    [workbenchDispatch],
  );

  /* ---------------------------------------------------------------- the view */

  return (
    <div className="ci-source" data-testid={`source-${path}`}>
      {/* The codepage lives in the status bar and the discard in the palette, as in VS Code; the
          only thing left above the body is the mark that says the file cannot be edited. While
          the decode is in progress the loading line below the body is what shows. */}
      {load.status !== "error" ? null : (
        <div className="ci-source__meta">
          <span className="ci-source__badge">{text.sourceView.readOnly}</span>
        </div>
      )}

      {load.status === "error" ? (
        <p className="ci-source__state ci-source__state--error" role="alert">
          {text.sourceView.error}
          <span className="ci-source__reason">{load.message}</span>
        </p>
      ) : null}

      <SourceBody paneShown={paneShown} bodyRef={bodyRef} codeWidth={codeWidth} languageId={languageId} load={load} scaleRef={scaleRef} containerRef={containerRef} outline={outline} tabId={tabId} path={path} workbench={workbench} chooseParagraph={chooseParagraph} revealLine={revealLine} openAsset={openAsset} namePresses={namePresses} />
      {load.status === "loading" ? (
        <p className="ci-source__state">{text.sourceView.loading}</p>
      ) : null}
    </div>
  );
}

/** The code beside the paragraph pane, with the column scale above the code. */
function SourceBody({
  paneShown,
  bodyRef,
  codeWidth,
  languageId,
  load,
  scaleRef,
  containerRef,
  outline,
  tabId,
  path,
  workbench,
  chooseParagraph,
  revealLine,
  openAsset,
  namePresses,
}: {
  paneShown: boolean;
  bodyRef: React.RefObject<HTMLDivElement | null>;
  codeWidth: number | null;
  languageId: string;
  load: Load;
  scaleRef: React.RefObject<HTMLSpanElement | null>;
  containerRef: React.RefObject<HTMLDivElement | null>;
  outline: CobolOutline | null;
  tabId: string;
  path: string;
  workbench: WorkbenchState;
  chooseParagraph: (next: { root?: string | null; shown?: string | null; }) => void;
  revealLine: (target: number) => void;
  openAsset: (asset: string) => void;
  namePresses: number;
}): ReactElement {
  return (
    <div
      className={`ci-source__body${paneShown ? "" : " ci-source__body--single"}`}
      ref={bodyRef}
      style={codeWidth === null ? undefined : ({ "--ci-code-width": `${codeWidth}px` } as CSSProperties)}
    >
      <div className="ci-source__code">
        {SCALED_LANGUAGES.has(languageId) && load.status === "ready" ? (
          <div className="ci-scale" aria-hidden="true">
            <span ref={scaleRef}>{COLS_LINE}</span>
          </div>
        ) : null}
        <div className="ci-code" ref={containerRef} data-testid="source-code" />
      </div>
      {paneShown && outline !== null ? (
        <ParagraphPane
          tabId={tabId}
          path={path}
          outline={outline}
          choice={paragraphChoiceOf(workbench, tabId)}
          onChoose={chooseParagraph}
          onReveal={revealLine}
          onOpenAsset={openAsset}
          selectionKey={namePresses}
        />
      ) : null}
    </div>
  );
}
