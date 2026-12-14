/**
 * The workbench state: which tabs are open, which one is active, and the visibility and size of the
 * side bar and the panel.
 *
 * Tab titles have their single source here; no screen keeps a label table of its own.
 */

import {
  createContext,
  useContext,
  useReducer,
  type Dispatch,
  type ReactElement,
  type ReactNode,
} from "react";
import { text } from "../i18n/text";

/** Tab kinds. `source`, `fix` and `transpile` bind to one asset; the rest open at most one tab each. */
export type TabKind = "source" | "graph" | "rules" | "report" | "settings" | "fix" | "transpile";

/** What the activity bar can put in the side bar. Findings live in the panel alone. */
export type SideView = "explorer" | "rules";

/** What the panel can show. */
export type PanelView = "problems" | "output";

export interface WorkbenchTab {
  /** A source tab is "source:<relative path>"; every other kind is its own name. */
  readonly id: string;
  readonly kind: TabKind;
  /** The tab's caption. For a source tab this is the file name. */
  readonly title: string;
  /** The relative path a source tab shows; null for every other kind. */
  readonly path: string | null;
  /** The line to reveal on opening, or null. */
  readonly line: number | null;
}

/** What the explorer has selected: the asset or the folder an analysis run covers. */
export interface TreeSelection {
  /** Path relative to the asset folder, as the tree row carries it. */
  readonly path: string;
  readonly kind: "file" | "folder";
}

export interface WorkbenchState {
  readonly tabs: readonly WorkbenchTab[];
  readonly activeTabId: string | null;
  /**
   * What the run command analyses: the explorer row last chosen, or the asset of the tab brought
   * forward since. Null while nothing is selected.
   */
  readonly selection: TreeSelection | null;
  readonly sideVisible: boolean;
  readonly sideWidth: number;
  readonly sideView: SideView;
  readonly panelVisible: boolean;
  readonly panelHeight: number;
  readonly panelView: PanelView;
  /**
   * Unsaved edited text, keyed by tab id. An inactive tab is not rendered, so the editor itself
   * cannot hold the text without losing it on every switch. The presence of a key is the dirty flag.
   */
  readonly drafts: Readonly<Record<string, string>>;
  /**
   * What the pane beside a source shows, keyed by tab id. It is kept here because the source editor
   * is unmounted whenever a tab of another kind is in front.
   */
  readonly paragraphs: Readonly<Record<string, ParagraphChoice>>;
}

/**
 * The sections or paragraphs chosen in one source tab, by outline key (cobolOutline): a name stays
 * the same through an edit, where a line number would move.
 */
export interface ParagraphChoice {
  /** Where the trace starts; null starts where execution does. */
  readonly root: string | null;
  /** Whose text the pane shows; null shows none. */
  readonly shown: string | null;
}

/** Side bar sizing. `min` keeps the panel usable; `oppositeMin` is what the editor must keep. */
export const SIDE_LIMITS = { initial: 280, min: 200, oppositeMin: 520 } as const;

/**
 * Panel sizing. `min` is a header plus two rows; `oppositeMin` is ten lines of editor. The default
 * leaves the detail pane a readable height: at 220 the tab row, the filter row and the table head
 * took all but about 130px of it.
 */
export const PANEL_LIMITS = { initial: 300, min: 120, oppositeMin: 200 } as const;

/** Pane-size keys as stored in the settings. */
export const PANE_SIZE_KEYS = { side: "sideWidth", panel: "panelHeight" } as const;

export const initialWorkbenchState: WorkbenchState = {
  tabs: [],
  activeTabId: null,
  selection: null,
  sideVisible: true,
  sideWidth: SIDE_LIMITS.initial,
  sideView: "explorer",
  panelVisible: true,
  panelHeight: PANEL_LIMITS.initial,
  panelView: "problems",
  drafts: {},
  paragraphs: {},
};

const NO_CHOICE: ParagraphChoice = { root: null, shown: null };

/** What the pane of a source tab shows. */
export function paragraphChoiceOf(state: WorkbenchState, id: string): ParagraphChoice {
  return state.paragraphs[id] ?? NO_CHOICE;
}

/** The id of an asset's tab, used both by the editor and by the draft lookup. */
export function sourceTabId(path: string): string {
  return `source:${path}`;
}

/** A tab for one asset. The same asset never opens twice. */
export function sourceTab(path: string, line: number | null = null): WorkbenchTab {
  const name = path.split("/").pop() ?? path;
  return { id: sourceTabId(path), kind: "source", title: name, path, line };
}

/** The tab id of the custom-rule editor. No rule can be called this: custom ids start with U. */
export const CUSTOM_RULES_TAB_ID = "rules:custom";

/** The description of one rule, as the engine wrote it. The caption carries the rule's name. */
export function ruleTab(ruleId: string, name = ""): WorkbenchTab {
  return {
    id: `rules:${ruleId}`,
    kind: "rules",
    title: name === "" ? ruleId : `${ruleId} ${name}`,
    path: ruleId,
    line: null,
  };
}

/** The custom-rule editor. */
export function customRulesTab(title: string): WorkbenchTab {
  return { id: CUSTOM_RULES_TAB_ID, kind: "rules", title, path: null, line: null };
}

/**
 * The call-graph editor. `path` carries the label of the node to centre on — the program a problems
 * row named, say — or null to open on the graph's own roots.
 */
export function graphTab(title: string, focusLabel: string | null = null): WorkbenchTab {
  return { id: "graph", kind: "graph", title, path: focusLabel, line: null };
}

/** The report editor. */
export function reportTab(title: string): WorkbenchTab {
  return { id: "report", kind: "report", title, path: null, line: null };
}

/** The settings editor. */
export function settingsTab(title: string): WorkbenchTab {
  return { id: "settings", kind: "settings", title, path: null, line: null };
}

/** The id of an asset's fix diff. It is its own tab, so the source stays open beside it. */
export function fixTabId(path: string): string {
  return `fix:${path}`;
}

/** A tab holding the fix proposal for one asset, against the original. */
export function fixTab(path: string): WorkbenchTab {
  const name = path.split("/").pop() ?? path;
  return { id: fixTabId(path), kind: "fix", title: `${name}（${text.fixView.title}）`, path, line: null };
}

/** The id of an asset's translation. Its own tab, so the COBOL source stays open beside it. */
export function transpileTabId(path: string): string {
  return `transpile:${path}`;
}

/** A tab holding the generated Python or Java for one asset, beside the COBOL. */
export function transpileTab(path: string): WorkbenchTab {
  const name = path.split("/").pop() ?? path;
  return {
    id: transpileTabId(path),
    kind: "transpile",
    title: `${name}（${text.transpileView.tab}）`,
    path,
    line: null,
  };
}

export type WorkbenchAction =
  | { type: "OPEN_TAB"; tab: WorkbenchTab }
  | { type: "CLOSE_TAB"; id: string }
  | { type: "CLOSE_ALL_TABS" }
  | { type: "ACTIVATE_TAB"; id: string }
  | { type: "SELECT"; selection: TreeSelection | null }
  | { type: "STEP_TAB"; step: 1 | -1 }
  | { type: "SET_DRAFT"; id: string; draft: string | null }
  /** Sets what a source tab's pane shows. A field left out keeps its value. */
  | { type: "SET_PARAGRAPH"; id: string; root?: string | null; shown?: string | null }
  | { type: "TOGGLE_SIDE" }
  | { type: "SHOW_SIDE"; view: SideView }
  | { type: "SET_SIDE_WIDTH"; width: number }
  | { type: "TOGGLE_PANEL" }
  | { type: "SHOW_PANEL"; view: PanelView }
  | { type: "SET_PANEL_HEIGHT"; height: number }
  | { type: "RESTORE_SIZES"; sideWidth?: number; panelHeight?: number };

/** Returns the per-tab record without the given tab's entry. */
function withoutDraft<T>(drafts: Readonly<Record<string, T>>, id: string): Record<string, T> {
  const next = { ...drafts };
  delete next[id];
  return next;
}

/**
 * Which tab to select after one is closed: the one that follows it, or the one before it when the
 * last tab was closed. Null when nothing is left.
 */
function nextActiveId(
  tabs: readonly WorkbenchTab[],
  closedIndex: number,
  activeId: string | null,
  closedId: string,
): string | null {
  if (activeId !== closedId) {
    return activeId;
  }
  const remaining = tabs.filter((tab) => tab.id !== closedId);
  if (remaining.length === 0) {
    return null;
  }
  return remaining[Math.min(closedIndex, remaining.length - 1)].id;
}

/** The tab kinds that show one asset. */
const ASSET_TAB_KINDS: ReadonlySet<TabKind> = new Set<TabKind>(["source", "fix", "transpile"]);

/**
 * The state with the selection moved to the asset the active tab shows, so the run button analyses
 * what is on screen. A tab that shows no asset leaves the selection where it was.
 */
function followActiveTab(state: WorkbenchState): WorkbenchState {
  const tab = activeTabOf(state);
  if (tab === null || tab.path === null || !ASSET_TAB_KINDS.has(tab.kind)) {
    return state;
  }
  if (state.selection?.path === tab.path && state.selection.kind === "file") {
    return state;
  }
  return { ...state, selection: { path: tab.path, kind: "file" } };
}

export function workbenchReducer(state: WorkbenchState, action: WorkbenchAction): WorkbenchState {
  switch (action.type) {
    case "SELECT":
      // Focusing a row selects it, and the keyboard both moves and focuses, so the same row is
      // selected twice per keypress. Standing still keeps the command list from being rebuilt.
      if (
        state.selection?.path === action.selection?.path &&
        state.selection?.kind === action.selection?.kind
      ) {
        return state;
      }
      return { ...state, selection: action.selection };

    case "SET_DRAFT": {
      const current = state.drafts[action.id];
      if (action.draft === null) {
        return current === undefined
          ? state
          : { ...state, drafts: withoutDraft(state.drafts, action.id) };
      }
      return current === action.draft
        ? state
        : { ...state, drafts: { ...state.drafts, [action.id]: action.draft } };
    }

    case "SET_PARAGRAPH": {
      const current = paragraphChoiceOf(state, action.id);
      const root = action.root === undefined ? current.root : action.root;
      const shown = action.shown === undefined ? current.shown : action.shown;
      return root === current.root && shown === current.shown
        ? state
        : { ...state, paragraphs: { ...state.paragraphs, [action.id]: { root, shown } } };
    }

    case "TOGGLE_SIDE":
    case "SHOW_SIDE":
    case "SET_SIDE_WIDTH":
    case "TOGGLE_PANEL":
    case "SHOW_PANEL":
    case "SET_PANEL_HEIGHT":
    case "RESTORE_SIZES":
      return layoutReducer(state, action);

    case "OPEN_TAB":
    case "CLOSE_TAB":
    case "CLOSE_ALL_TABS":
    case "ACTIVATE_TAB":
    case "STEP_TAB":
      return tabsReducer(state, action);

    default: {
      const exhaustive: never = action;
      return exhaustive;
    }
  }
}

/** The actions that show, hide and size the side bar and the panel. */
type LayoutAction = Extract<
  WorkbenchAction,
  {
    type:
      | "TOGGLE_SIDE"
      | "SHOW_SIDE"
      | "SET_SIDE_WIDTH"
      | "TOGGLE_PANEL"
      | "SHOW_PANEL"
      | "SET_PANEL_HEIGHT"
      | "RESTORE_SIZES";
  }
>;

/** The layout of the workbench: which side view and panel show, and their sizes. */
function layoutReducer(state: WorkbenchState, action: LayoutAction): WorkbenchState {
  switch (action.type) {
    case "TOGGLE_SIDE":
      return { ...state, sideVisible: !state.sideVisible };

    case "SHOW_SIDE":
      // Choosing the current view again collapses the side bar, as the activity bar does.
      return state.sideVisible && state.sideView === action.view
        ? { ...state, sideVisible: false }
        : { ...state, sideVisible: true, sideView: action.view };

    case "SET_SIDE_WIDTH":
      return { ...state, sideWidth: action.width };

    case "TOGGLE_PANEL":
      return { ...state, panelVisible: !state.panelVisible };

    case "SHOW_PANEL":
      return state.panelVisible && state.panelView === action.view
        ? { ...state, panelVisible: false }
        : { ...state, panelVisible: true, panelView: action.view };

    case "SET_PANEL_HEIGHT":
      return { ...state, panelHeight: action.height };

    case "RESTORE_SIZES":
      return {
        ...state,
        sideWidth: Math.max(SIDE_LIMITS.min, Math.round(action.sideWidth ?? state.sideWidth)),
        panelHeight: Math.max(PANEL_LIMITS.min, Math.round(action.panelHeight ?? state.panelHeight)),
      };

    default: {
      const exhaustive: never = action;
      return exhaustive;
    }
  }
}

/** The actions that open, close and move between tabs. */
type TabAction = Extract<
  WorkbenchAction,
  {
    type:
      | "OPEN_TAB"
      | "CLOSE_TAB"
      | "CLOSE_ALL_TABS"
      | "ACTIVATE_TAB"
      | "STEP_TAB";
  }
>;

/** The tabs: opening, closing, activating and stepping through them. */
function tabsReducer(state: WorkbenchState, action: TabAction): WorkbenchState {
  switch (action.type) {
    case "OPEN_TAB": {
      const existing = state.tabs.find((tab) => tab.id === action.tab.id);
      if (existing === undefined) {
        return followActiveTab({
          ...state,
          tabs: [...state.tabs, action.tab],
          activeTabId: action.tab.id,
        });
      }
      // An open tab is not opened again; only what the request points at is replaced — the line for
      // a source tab, and the node to centre on for the call graph.
      return followActiveTab({
        ...state,
        tabs: state.tabs.map((tab) =>
          tab.id === action.tab.id ? { ...tab, path: action.tab.path, line: action.tab.line } : tab,
        ),
        activeTabId: action.tab.id,
      });
    }

    case "CLOSE_TAB": {
      const index = state.tabs.findIndex((tab) => tab.id === action.id);
      if (index < 0) {
        return state;
      }
      const closed = {
        ...state,
        tabs: state.tabs.filter((tab) => tab.id !== action.id),
        activeTabId: nextActiveId(state.tabs, index, state.activeTabId, action.id),
        drafts: withoutDraft(state.drafts, action.id),
        paragraphs: withoutDraft(state.paragraphs, action.id),
      };
      // Closing a tab behind the active one moves nothing, so the explorer keeps its selection.
      return closed.activeTabId === state.activeTabId ? closed : followActiveTab(closed);
    }

    case "CLOSE_ALL_TABS":
      // A tab id names an asset by its path relative to the asset folder, so tabs opened from one
      // folder mean nothing once another is chosen. The caller releases their models and decodes.
      // The selection goes with them: that path names nothing in the folder being opened.
      return { ...state, tabs: [], activeTabId: null, drafts: {}, paragraphs: {}, selection: null };

    case "ACTIVATE_TAB":
      return state.tabs.some((tab) => tab.id === action.id)
        ? followActiveTab({ ...state, activeTabId: action.id })
        : state;

    case "STEP_TAB": {
      if (state.tabs.length === 0) {
        return state;
      }
      const current = state.tabs.findIndex((tab) => tab.id === state.activeTabId);
      // Wrap around at either end; with nothing selected, count from the first tab.
      const next = (Math.max(current, 0) + action.step + state.tabs.length) % state.tabs.length;
      return followActiveTab({ ...state, activeTabId: state.tabs[next].id });
    }

    default: {
      const exhaustive: never = action;
      return exhaustive;
    }
  }
}

const StateContext = createContext<WorkbenchState | null>(null);
const DispatchContext = createContext<Dispatch<WorkbenchAction> | null>(null);

export interface WorkbenchProviderProps {
  children: ReactNode;
  /** Overrides the initial state, so a test can render from any state. */
  initial?: WorkbenchState;
}

export function WorkbenchProvider({ children, initial }: WorkbenchProviderProps): ReactElement {
  const [state, dispatch] = useReducer(workbenchReducer, initial ?? initialWorkbenchState);
  return (
    <StateContext.Provider value={state}>
      <DispatchContext.Provider value={dispatch}>{children}</DispatchContext.Provider>
    </StateContext.Provider>
  );
}

export function useWorkbench(): WorkbenchState {
  const state = useContext(StateContext);
  if (state === null) {
    throw new Error("useWorkbench must be used inside WorkbenchProvider");
  }
  return state;
}

export function useWorkbenchDispatch(): Dispatch<WorkbenchAction> {
  const dispatch = useContext(DispatchContext);
  if (dispatch === null) {
    throw new Error("useWorkbenchDispatch must be used inside WorkbenchProvider");
  }
  return dispatch;
}

/** The active tab, or null when nothing is open. */
export function activeTabOf(state: WorkbenchState): WorkbenchTab | null {
  return state.tabs.find((tab) => tab.id === state.activeTabId) ?? null;
}

/** That tab's edited text, or null when it has not been edited. */
export function draftOf(state: WorkbenchState, id: string): string | null {
  return state.drafts[id] ?? null;
}

/** Whether the tab holds unsaved edits. */
export function isTabDirty(state: WorkbenchState, id: string): boolean {
  return state.drafts[id] !== undefined;
}
