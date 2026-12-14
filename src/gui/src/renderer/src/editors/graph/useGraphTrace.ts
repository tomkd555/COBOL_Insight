import type { GraphState } from "./GraphEditor";
import type { AssetInventoryItem, GraphData } from "../../../../shared/ipc";
import { type ProjectState, artifactItems, structureState } from "../../state/projectStore";
import {
  type TraceRow,
  buildTrace,
  flattenTrace,
  initialExpanded,
  type TraceNode,
} from "../../model/traceTree";
import { useEffect, useMemo, useRef } from "react";
import { api, errorMessage } from "../../api";
import { type GraphFilter } from "../../model/graphFilter";
import { isGraphNodeKind } from "../../model/graphLayout";
import { rowPathTo } from "../../model/paragraphTrace";

const EMPTY_GRAPH: GraphData = { nodes: [], edges: [], paragraphs: [], paragraphEdges: [] };

/** The rows from a root down to the row of that id; empty when the tree holds no such row. */
function pathToRow(nodes: readonly TraceNode[], rowId: string): TraceNode[] {
  for (const node of nodes) {
    if (node.id === rowId) {
      return [node];
    }
    const below = pathToRow(node.children, rowId);
    if (below.length > 0) {
      return [node, ...below];
    }
  }
  return [];
}

/** Reads the call graph once the engine is free, and builds the trace tree and its rows from it. */
export function useGraphTrace({
  project,
  dbPath,
  inputDir,
  setState,
  waiting,
  runId,
  state,
  focusLabel,
  appliedFocusRef,
  setFilter,
  setSelectedNodeId,
  setOutsideSelections,
  searchInput,
  setExpanded,
  expanded,
  selectedRowId,
  selectedNodeId,
  setSelectedRowId,
}: {
  project: ProjectState;
  dbPath: string | null;
  inputDir: string | null;
  setState: React.Dispatch<React.SetStateAction<GraphState>>;
  waiting: boolean;
  runId: number;
  state: GraphState;
  focusLabel: string | null;
  appliedFocusRef: React.RefObject<string | null>;
  setFilter: React.Dispatch<React.SetStateAction<GraphFilter>>;
  setSelectedNodeId: React.Dispatch<React.SetStateAction<string | null>>;
  setOutsideSelections: React.Dispatch<React.SetStateAction<number>>;
  searchInput: string;
  setExpanded: React.Dispatch<React.SetStateAction<Record<string, boolean>>>;
  expanded: Record<string, boolean>;
  selectedRowId: string | null;
  selectedNodeId: string | null;
  setSelectedRowId: React.Dispatch<React.SetStateAction<string | null>>;
}): { data: GraphData; inventory: readonly AssetInventoryItem[]; rows: TraceRow[]; roots: TraceNode[]; structure: "reading" | "unread" | null } {
// The drawing comes from the last scan, so it says when a write is still to be read into it.
const structure = structureState(project);
useEffect(() => {
  if (dbPath === null || inputDir === null) {
    setState({ status: "idle" });
    return;
  }
  if (waiting) {
    return;
  }
  let cancelled = false;
  // A graph on screen stays while it is read again, so the reader's zoom, pan and scroll survive.
  setState((current) =>
    current.status === "ready" ? { ...current, reading: true } : { status: "loading" },
  );
  api()
    .readGraph(dbPath, inputDir)
    .then((data) => {
      if (!cancelled) {
        setState({ status: "ready", data, reading: false });
      }
    })
    .catch((error: unknown) => {
      if (!cancelled) {
        setState({ status: "error", message: errorMessage(error) });
      }
    });
  return () => {
    cancelled = true;
  };
}, [dbPath, inputDir, runId, waiting]);

const data = state.status === "ready" ? state.data : EMPTY_GRAPH;
const inventory = artifactItems(project.inventory);

// The tab can be opened on a node named elsewhere — the program of a problems row, say. The label
// is applied once: a graph read again leaves the reader's own selection and filter as they are.
useEffect(() => {
  if (focusLabel === null || state.status !== "ready" || appliedFocusRef.current === focusLabel) {
    return;
  }
  const target = focusLabel.toUpperCase();
  const node = data.nodes.find(
    (candidate) => isGraphNodeKind(candidate.type) && candidate.label.toUpperCase() === target,
  );
  if (node !== undefined) {
    const id = String(node.id);
    setFilter((current) => ({ ...current, focusId: id }));
    setSelectedNodeId(id);
    appliedFocusRef.current = focusLabel;
    setOutsideSelections((count) => count + 1);
  }
}, [focusLabel, data, state.status]);

useEffect(() => {
  const id = window.setTimeout(() => {
    setFilter((current) => (current.search === searchInput ? current : { ...current, search: searchInput }));
  }, 150);
  return () => window.clearTimeout(id);
}, [searchInput]);

const roots = useMemo(() => buildTrace(data, inventory), [data, inventory]);
// A tree read again keeps the rows the reader opened or closed; rows new to it start as a fresh
// tree would.
useEffect(() => {
  setExpanded((current) => ({ ...initialExpanded(roots), ...current }));
}, [roots]);

const rows = useMemo(() => flattenTrace(roots, expanded), [roots, expanded]);

// The tree follows a selection it did not make itself, such as the node the tab was opened on: the
// rows above the node's first row are opened and that row is selected.
const selectedRowRef = useRef(selectedRowId);
selectedRowRef.current = selectedRowId;
useEffect(() => {
  if (selectedNodeId === null) {
    return;
  }
  // The row already selected stays where it stands for the node; the rows above it are opened all
  // the same, since the reader may have closed one of them.
  const current = selectedRowRef.current;
  const held = current === null ? [] : pathToRow(roots, current);
  const rowPath =
    held[held.length - 1]?.graphId === selectedNodeId
      ? held.map((node) => node.id)
      : rowPathTo(roots, selectedNodeId);
  if (rowPath.length === 0) {
    return;
  }
  setExpanded((open) => ({
    ...open,
    ...Object.fromEntries(rowPath.slice(0, -1).map((rowId) => [rowId, true])),
  }));
  setSelectedRowId(rowPath[rowPath.length - 1]);
}, [selectedNodeId, roots]);
  return { data, inventory, rows, roots, structure };
}
