import type { ThemeName } from "../../theme";
import {
  type GraphElement,
  buildGraphElements,
  NODE_KINDS,
  isGraphNodeKind,
  nodeKindStyles,
} from "../../model/graphLayout";
import { type GraphNodeDetail, nodeDetail } from "../../model/graphDetail";
import { type TraceRow, type TraceNode } from "../../model/traceTree";
import { useEffect, useMemo, useRef, useState, type ReactElement } from "react";
import type { GraphData } from "../../../../shared/ipc";
import { text } from "../../i18n/text";
import { engineBusy, useProject } from "../../state/projectStore";
import { sourceTab, useWorkbenchDispatch } from "../../state/workbenchStore";
import {
  DEPTH_LIMITS,
  INITIAL_GRAPH_FILTER,
  indexGraph,
  nodeKindCounts,
  toggleKind,
  visibleNodeIds,
  withDepth,
  type GraphFilter,
} from "../../model/graphFilter";
import { useResolvedTheme } from "../../state/useTheme";
import { rowPathTo } from "../../model/paragraphTrace";
import { useGraphTrace } from "./useGraphTrace";
import { GraphCanvas, type GraphCanvasHandle } from "./GraphCanvas";
import { GraphDetailPane, NodeSwatch } from "./GraphDetailPane";
import { TraceTree } from "./TraceTree";

/** How the call graph stands. "error" is kept apart from an empty graph on purpose. */
export type GraphState =
  | { readonly status: "idle" }
  | { readonly status: "loading" }
  /** `reading` while the graph is read again; the last drawing and tree stay meanwhile. */
  | { readonly status: "ready"; readonly data: GraphData; readonly reading: boolean }
  | { readonly status: "error"; readonly message: string };

export interface GraphEditorProps {
  /** The label of the node to centre on, or null to open on the graph's roots. */
  focusLabel: string | null;
}


/**
 * The call-graph editor: the execution-order tree on the left, the drawing in the middle and the
 * selected node's calls on the right.
 *
 * The data is what scan already wrote into the project file; this view launches no subcommand of
 * its own. Selection is shared between the tree and the canvas in both directions, so the keyboard
 * reaches everything the mouse does.
 */
export function GraphEditor({ focusLabel }: GraphEditorProps): ReactElement {
  const theme = useResolvedTheme();
  const project = useProject();
  const dispatch = useWorkbenchDispatch();
  const canvasRef = useRef<GraphCanvasHandle>(null);

  const [state, setState] = useState<GraphState>({ status: "idle" });
  const [filter, setFilter] = useState<GraphFilter>(INITIAL_GRAPH_FILTER);
  const [selectedNodeId, setSelectedNodeId] = useState<string | null>(null);
  const [selectedRowId, setSelectedRowId] = useState<string | null>(null);
  const [expanded, setExpanded] = useState<Record<string, boolean>>({});
  const [layoutRunning, setLayoutRunning] = useState(false);
  /** Counts the selections made outside the tree, so the tree moves its Tab stop for each one. */
  const [outsideSelections, setOutsideSelections] = useState(0);
  const appliedFocusRef = useRef<string | null>(null);
  // Typing moves this at once; the filter (and the walk it triggers) follows 150ms later, so a fast
  // typist does not re-walk the graph on every keystroke.
  const [searchInput, setSearchInput] = useState(INITIAL_GRAPH_FILTER.search);

  const dbPath = project.dbPath;
  const inputDir = project.inputDir;
  // The project file holds every folder ever scanned, so the graph is read for this one alone; and
  // it is read again after each run, which is when the folder's own graph has changed.
  const runId = project.runId;
  // A scan rewrites the project file, so the read waits for a run in progress and for the scan that
  // follows a save; the graph on screen stays until then.
  const waiting = engineBusy(project);
  const { data, inventory, rows, roots, structure } = useGraphTrace({ project, dbPath, inputDir, setState, waiting, runId, state, focusLabel, appliedFocusRef, setFilter, setSelectedNodeId, setOutsideSelections, searchInput, setExpanded, expanded, selectedRowId, selectedNodeId, setSelectedRowId });
  const graphIndex = useMemo(() => indexGraph(data), [data]);
  const visibleIds = useMemo(() => visibleNodeIds(graphIndex, filter), [graphIndex, filter]);
  const elements = useMemo(() => buildGraphElements(data, visibleIds), [data, visibleIds]);
  const counts = useMemo(() => nodeKindCounts(graphIndex, filter), [graphIndex, filter]);
  const kindStyles = useMemo(() => nodeKindStyles(theme), [theme]);
  const detail = useMemo(
    () => (selectedNodeId === null ? null : nodeDetail(data, selectedNodeId, inventory)),
    [data, selectedNodeId, inventory],
  );
  const drawableCount = useMemo(
    () => data.nodes.filter((node) => isGraphNodeKind(node.type)).length,
    [data],
  );

  /** The focused node's label, so the "clear focus" button can name what it would clear. */
  const focusedLabel = useMemo(
    () => data.nodes.find((node) => String(node.id) === filter.focusId)?.label ?? null,
    [data, filter.focusId],
  );
  const [lastFocusLabel, setLastFocusLabel] = useState<string | null>(null);
  useEffect(() => {
    if (focusedLabel !== null) {
      setLastFocusLabel(focusedLabel);
    }
  }, [focusedLabel]);
  const clearFocusLabel = focusedLabel ?? lastFocusLabel;

  const openAsset = (path: string, line: number | null): void => {
    dispatch({ type: "OPEN_TAB", tab: sourceTab(path, line) });
  };

  /** A row of the tree was chosen: centre the drawing on the node it stands for. */
  const selectTraceNode = (node: TraceNode): void => {
    setSelectedRowId(node.id);
    if (node.graphId !== null) {
      setSelectedNodeId(node.graphId);
      setFilter((current) => ({ ...current, focusId: node.graphId }));
    }
  };

  /** A node on the canvas was tapped: move the tree's selection to the row that stands for it. */
  const selectGraphNode = (id: string): void => {
    setSelectedNodeId(id);
    setOutsideSelections((count) => count + 1);
    // A row already in view is taken; one under a closed row has the rows above it opened first.
    const visible = rows.find((row) => row.node.graphId === id);
    const rowPath = visible === undefined ? rowPathTo(roots, id) : [visible.node.id];
    setExpanded((current) => ({
      ...current,
      ...Object.fromEntries(rowPath.slice(0, -1).map((rowId) => [rowId, true])),
    }));
    setSelectedRowId(rowPath[rowPath.length - 1] ?? null);
  };

  if (state.status === "idle") {
    return (
      <p className="ci-graph__state">
        {project.inputDir === null ? text.empty.noFolder : text.empty.notAnalysed}
      </p>
    );
  }
  if (state.status === "loading") {
    return <p className="ci-graph__state">{text.graph.loading}</p>;
  }
  if (state.status === "error") {
    return (
      <p className="ci-graph__state ci-graph__state--error" role="alert">
        {text.graph.error}
        <span className="ci-graph__reason">{state.message}</span>
      </p>
    );
  }
  if (drawableCount === 0) {
    return <p className="ci-graph__state">{text.graph.noNodes}</p>;
  }

  return (
    <div className="ci-graph" data-testid="graph-editor">
      <GraphToolbar searchInput={searchInput} setSearchInput={setSearchInput} filter={filter} setFilter={setFilter} setSelectedNodeId={setSelectedNodeId} setSelectedRowId={setSelectedRowId} clearFocusLabel={clearFocusLabel} canvasRef={canvasRef} visibleIds={visibleIds} drawableCount={drawableCount} />

      {/* A kind the project has none of is not offered. Its swatch is the legend for the kind. */}
      <div className="ci-chips" role="group" aria-label={text.graph.kinds}>
        {NODE_KINDS.filter((kind) => counts[kind] > 0).map((kind) => {
          const style = kindStyles.find((candidate) => candidate.kind === kind);
          return (
            <button
              key={kind}
              type="button"
              className={`ci-chip${filter.kinds[kind] ? " ci-chip--on" : ""}`}
              aria-pressed={filter.kinds[kind]}
              onClick={() => setFilter(toggleKind(filter, kind))}
              data-testid={`graph-kind-${kind}`}
            >
              {style === undefined ? null : <NodeSwatch style={style} />}
              {text.graph.nodeKind[kind]}
              <span className="ci-chip__count">{counts[kind]}</span>
            </button>
          );
        })}
      </div>

      {structure === null ? null : (
        <p className="ci-pane__note" role="status" data-testid="graph-structure">
          {structure === "reading" ? text.graph.structureReading : text.graph.structureUnread}
        </p>
      )}

      <GraphBody rows={rows} selectedRowId={selectedRowId} outsideSelections={outsideSelections} selectTraceNode={selectTraceNode} setExpanded={setExpanded} expanded={expanded} openAsset={openAsset} state={state} layoutRunning={layoutRunning} canvasRef={canvasRef} elements={elements} selectedNodeId={selectedNodeId} theme={theme} selectGraphNode={selectGraphNode} setLayoutRunning={setLayoutRunning} detail={detail} />
    </div>
  );
}

/** The trace tree beside the canvas, and the detail of the selected node. */
function GraphBody({
  rows,
  selectedRowId,
  outsideSelections,
  selectTraceNode,
  setExpanded,
  expanded,
  openAsset,
  state,
  layoutRunning,
  canvasRef,
  elements,
  selectedNodeId,
  theme,
  selectGraphNode,
  setLayoutRunning,
  detail,
}: {
  rows: TraceRow[];
  selectedRowId: string | null;
  outsideSelections: number;
  selectTraceNode: (node: TraceNode) => void;
  setExpanded: React.Dispatch<React.SetStateAction<Record<string, boolean>>>;
  expanded: Record<string, boolean>;
  openAsset: (path: string, line: number | null) => void;
  state: { readonly status: "ready"; readonly data: GraphData; readonly reading: boolean; };
  layoutRunning: boolean;
  canvasRef: React.RefObject<GraphCanvasHandle | null>;
  elements: GraphElement[];
  selectedNodeId: string | null;
  theme: ThemeName;
  selectGraphNode: (id: string) => void;
  setLayoutRunning: React.Dispatch<React.SetStateAction<boolean>>;
  detail: GraphNodeDetail | null;
}): ReactElement {
  return (
    <div className="ci-graph__body">
      <TraceTree
        rows={rows}
        selectedId={selectedRowId}
        selectionKey={outsideSelections}
        onSelect={selectTraceNode}
        onToggle={(id) => setExpanded({ ...expanded, [id]: expanded[id] !== true })}
        onOpen={openAsset}
      />
      <div className="ci-graph__stage">
        {state.reading ? (
          <p className="ci-graph__laying" data-testid="graph-rereading">
            {text.graph.rereading}
          </p>
        ) : layoutRunning ? (
          <p className="ci-graph__laying" data-testid="graph-laying">
            {text.graph.laying}
          </p>
        ) : null}
        <GraphCanvas
          ref={canvasRef}
          elements={elements}
          selectedId={selectedNodeId}
          theme={theme}
          onSelectNode={selectGraphNode}
          onLayoutRunning={setLayoutRunning}
        />
      </div>
      <GraphDetailPane detail={detail} theme={theme} onOpenAsset={openAsset} />
    </div>
  );
}

function GraphToolbar({
  searchInput,
  setSearchInput,
  filter,
  setFilter,
  setSelectedNodeId,
  setSelectedRowId,
  clearFocusLabel,
  canvasRef,
  visibleIds,
  drawableCount,
}: {
  searchInput: string;
  setSearchInput: React.Dispatch<React.SetStateAction<string>>;
  filter: GraphFilter;
  setFilter: React.Dispatch<React.SetStateAction<GraphFilter>>;
  setSelectedNodeId: React.Dispatch<React.SetStateAction<string | null>>;
  setSelectedRowId: React.Dispatch<React.SetStateAction<string | null>>;
  clearFocusLabel: string | null;
  canvasRef: React.RefObject<GraphCanvasHandle | null>;
  visibleIds: Set<string>;
  drawableCount: number;
}): ReactElement {
  return (
    <div className="ci-graph__toolbar">
      <span className="ci-graph__group">
        <input
          type="search"
          className="ci-input"
          placeholder={text.graph.search}
          aria-label={text.graph.search}
          value={searchInput}
          onChange={(event) => setSearchInput(event.target.value)}
          data-testid="graph-search"
        />
      </span>
      <span className="ci-graph__group">
        <label className="ci-graph__depth">
          {text.graph.depth}
          <input
            type="range"
            min={DEPTH_LIMITS.min}
            max={DEPTH_LIMITS.max}
            step={1}
            value={filter.depth}
            aria-label={text.graph.depthLabel}
            onChange={(event) => setFilter(withDepth(filter, Number(event.target.value)))}
            data-testid="graph-depth"
          />
          <span>
            {filter.depth}/{DEPTH_LIMITS.max}
          </span>
        </label>
        <button
          type="button"
          className="ci-button"
          disabled={filter.focusId === null}
          onClick={() => {
            setFilter({ ...filter, focusId: null });
            setSelectedNodeId(null);
            setSelectedRowId(null);
          }}
          data-testid="graph-recenter"
        >
          {clearFocusLabel === null
            ? text.graph.clearFocusNone
            : text.graph.clearFocus(clearFocusLabel)}
        </button>
      </span>
      <span className="ci-graph__group">
        <button
          type="button"
          className="ci-button ci-button--quiet ci-button--icon"
          aria-label={text.graph.zoomOut}
          title={text.graph.zoomOut}
          onClick={() => canvasRef.current?.zoomBy(1 / 1.2)}
          data-testid="graph-zoom-out"
        >
          <span className="codicon codicon-zoom-out" aria-hidden="true" />
        </button>
        <button
          type="button"
          className="ci-button ci-button--quiet ci-button--icon"
          aria-label={text.graph.zoomIn}
          title={text.graph.zoomIn}
          onClick={() => canvasRef.current?.zoomBy(1.2)}
          data-testid="graph-zoom-in"
        >
          <span className="codicon codicon-zoom-in" aria-hidden="true" />
        </button>
        <button
          type="button"
          className="ci-button"
          onClick={() => canvasRef.current?.fit()}
          data-testid="graph-fit"
        >
          {text.graph.fit}
        </button>
      </span>
      <span className="ci-graph__group">
        <span className="ci-graph__count" data-testid="graph-count">
          {text.graph.nodeCount(visibleIds.size, drawableCount)}
        </span>
      </span>
    </div>
  );
}
