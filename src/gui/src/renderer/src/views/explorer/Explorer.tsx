import { useMemo, useRef, useState, type KeyboardEvent, type ReactElement } from "react";
import { text } from "../../i18n/text";
import { artifactItems, useProject } from "../../state/projectStore";
import { activeTabOf, useWorkbench, useWorkbenchDispatch } from "../../state/workbenchStore";
import {
  ASSET_TYPE_FILTERS,
  buildTreeRows,
  countFindingsByFile,
  toggleCollapsed,
  type AssetTypeCode,
  type AssetTypeFilter,
  type TreeRow,
} from "../../model/assetTree";
import { ImportDialog } from "./ImportDialog";

export interface ExplorerProps {
  onOpenAsset: (path: string, line: number | null) => void;
}

/** The kind filter's label. */
function filterLabel(filter: AssetTypeFilter): string {
  return text.assetType[filter];
}

/** The codicon glyph that stands for an asset kind. */
function badgeIcon(type: AssetTypeCode): string {
  switch (type) {
    case "cobol":
      return "symbol-method";
    case "copybook":
      return "symbol-snippet";
    case "jcl":
      return "list-ordered";
    case "bms":
      return "layout";
    case "sql":
      return "database";
    case "easytrieve":
      return "table";
    case "ims":
      return "type-hierarchy";
    case "other":
      return "file";
  }
}

/**
 * The asset explorer: the tree of scanned assets, with a name filter and a kind filter.
 *
 * The tree is a real ARIA tree: rows carry their level and their expanded state, one row holds the
 * tab stop, and the arrow keys move between rows and open and close folders. With no folder open
 * the view is empty: the welcome screen is where that is said, once for all regions.
 */
export function Explorer({ onOpenAsset }: ExplorerProps): ReactElement {
  const project = useProject();
  const workbench = useWorkbench();
  const workbenchDispatch = useWorkbenchDispatch();
  const activeTabPath = activeTabOf(workbench)?.path ?? null;
  const [search, setSearch] = useState("");
  const [typeFilter, setTypeFilter] = useState<AssetTypeFilter>("all");
  const [collapsed, setCollapsed] = useState<ReadonlySet<string>>(new Set());
  const [importing, setImporting] = useState(false);
  // The selection is what the run command analyses, held in the workbench store where the title bar
  // and the palette reach it, and it follows the active tab. The keyboard focus is this tree's own,
  // so a tab switch leaves it on the row the arrow keys last reached.
  const selectedPath = workbench.selection?.path ?? activeTabPath;
  const [focusedPath, setFocusedPath] = useState<string | null>(null);
  const select = (row: TreeRow): void => {
    workbenchDispatch({ type: "SELECT", selection: { path: row.path, kind: row.kind } });
  };
  const treeRef = useRef<HTMLDivElement | null>(null);

  const findingCounts = useMemo(
    () =>
      countFindingsByFile(
        artifactItems(project.findings),
        artifactItems(project.sqlFindings),
      ),
    [project.findings, project.sqlFindings],
  );

  const rows = useMemo(
    () =>
      buildTreeRows(artifactItems(project.inventory), {
        search,
        type: typeFilter,
        collapsed,
        findingCounts,
      }),
    [project.inventory, search, typeFilter, collapsed, findingCounts],
  );

  const activate = (row: TreeRow): void => {
    if (row.kind === "folder") {
      setCollapsed(toggleCollapsed(collapsed, row.path));
    } else {
      onOpenAsset(row.path, null);
    }
  };

  const onKeyDown = (event: KeyboardEvent<HTMLDivElement>): void => {
    const index = rows.findIndex((row) => row.path === (focusedPath ?? selectedPath));
    const current = index < 0 ? 0 : index;
    const row = rows[current];
    if (row === undefined) {
      return;
    }
    const move = (to: number): void => {
      event.preventDefault();
      const target = rows[Math.min(Math.max(to, 0), rows.length - 1)];
      setFocusedPath(target.path);
      select(target);
      queueMicrotask(() =>
        treeRef.current
          ?.querySelector<HTMLElement>(`[data-testid="tree-${CSS.escape(target.path)}"]`)
          ?.focus(),
      );
    };
    switch (event.key) {
      case "ArrowDown":
        move(current + 1);
        break;
      case "ArrowUp":
        move(current - 1);
        break;
      case "Home":
        move(0);
        break;
      case "End":
        move(rows.length - 1);
        break;
      case "ArrowRight":
        if (row.kind === "folder" && !row.expanded) {
          event.preventDefault();
          setCollapsed(toggleCollapsed(collapsed, row.path));
        }
        break;
      case "ArrowLeft":
        if (row.kind === "folder" && row.expanded) {
          event.preventDefault();
          setCollapsed(toggleCollapsed(collapsed, row.path));
        }
        break;
      case "Enter":
      case " ":
        event.preventDefault();
        activate(row);
        break;
      default:
        break;
    }
  };

  const body = ((): ReactElement | null => {
    if (project.mode === "running" && project.inventory.status === "none") {
      return <p className="ci-explorer__state">{text.explorer.loading}</p>;
    }
    if (project.inventory.status === "error") {
      return (
        <p className="ci-explorer__state ci-explorer__state--error" role="alert">
          {text.explorer.error}
          <span className="ci-explorer__reason">{project.inventory.message}</span>
        </p>
      );
    }
    if (project.inventory.status === "none") {
      return <p className="ci-explorer__state">{text.empty.notAnalysed}</p>;
    }
    if (rows.length === 0) {
      return (
        <p className="ci-explorer__state" data-testid="tree-no-match">
          {text.explorer.noMatch}
        </p>
      );
    }
    const tabStop =
      [focusedPath, selectedPath].find((path) => rows.some((row) => row.path === path)) ??
      rows[0].path;
    return (
      <ExplorerTree treeRef={treeRef} onKeyDown={onKeyDown} rows={rows} selectedPath={selectedPath} tabStop={tabStop} setFocusedPath={setFocusedPath} select={select} activate={activate} />
    );
  })();

  if (project.inputDir === null) {
    return (
      <div className="ci-explorer">
        <p className="ci-explorer__state">{text.empty.noFolder}</p>
      </div>
    );
  }

  return (
    <div className="ci-explorer">
      <div className="ci-explorer__toolbar">
        <button
          type="button"
          className="ci-button"
          onClick={() => setImporting(true)}
          data-testid="explorer-import"
        >
          {text.import.open}
        </button>
      </div>
      <ExplorerFilters search={search} setSearch={setSearch} typeFilter={typeFilter} setTypeFilter={setTypeFilter} />
      {body}
      {importing ? (
        <ImportDialog inputDir={project.inputDir} onClose={() => setImporting(false)} />
      ) : null}
    </div>
  );
}

/** The explorer's filters: the name filter and the asset kind. */
function ExplorerFilters({
  search,
  setSearch,
  typeFilter,
  setTypeFilter,
}: {
  search: string;
  setSearch: React.Dispatch<React.SetStateAction<string>>;
  typeFilter: AssetTypeFilter;
  setTypeFilter: React.Dispatch<React.SetStateAction<AssetTypeFilter>>;
}): ReactElement {
  return (
    <div className="ci-explorer__filters">
      <input
        type="search"
        className="ci-input"
        placeholder={text.explorer.search}
        aria-label={text.explorer.searchLabel}
        value={search}
        onChange={(event) => setSearch(event.target.value)}
        data-testid="explorer-search"
      />
      <select
        className="ci-select"
        aria-label={text.explorer.typeLabel}
        value={typeFilter}
        onChange={(event) => setTypeFilter(event.target.value as AssetTypeFilter)}
        data-testid="explorer-type-filter"
      >
        {ASSET_TYPE_FILTERS.map((filter) => (
          <option key={filter} value={filter}>
            {filterLabel(filter)}
          </option>
        ))}
      </select>
    </div>
  );
}

/** The asset tree, one row per folder or asset, with the keyboard moving the focus. */
function ExplorerTree({
  treeRef,
  onKeyDown,
  rows,
  selectedPath,
  tabStop,
  setFocusedPath,
  select,
  activate,
}: {
  treeRef: React.RefObject<HTMLDivElement | null>;
  onKeyDown: (event: KeyboardEvent<HTMLDivElement>) => void;
  rows: TreeRow[];
  selectedPath: string | null;
  tabStop: string;
  setFocusedPath: React.Dispatch<React.SetStateAction<string | null>>;
  select: (row: TreeRow) => void;
  activate: (row: TreeRow) => void;
}): ReactElement {
  return (
    <div
      ref={treeRef}
      role="tree"
      aria-label={text.explorer.tree}
      className="ci-tree"
      onKeyDown={onKeyDown}
      data-testid="asset-tree"
    >
      {rows.map((row) => (
        <div
          key={`${row.kind}:${row.path}`}
          role="treeitem"
          aria-level={row.depth + 1}
          aria-expanded={row.kind === "folder" ? row.expanded : undefined}
          // The selected row is what the run command analyses, so it is the row that is marked.
          // Until anything is selected the open asset is, as it was before the tree had one.
          aria-selected={selectedPath === row.path}
          tabIndex={row.path === tabStop ? 0 : -1}
          className={`ci-tree__row ci-tree__row--${row.kind}`}
          // One inset down the whole column: a root row starts where the toolbar and the filters
          // above it start (12px, styles/lists.css), and each level indents by 12 from there.
          style={{ paddingInlineStart: `${row.depth * 12 + 12}px` }}
          onClick={() => {
            setFocusedPath(row.path);
            select(row);
            activate(row);
          }}
          onFocus={() => setFocusedPath(row.path)}
          data-testid={`tree-${row.path}`}
        >
          <span
            className={`codicon ${
              row.kind === "folder"
                ? row.expanded
                  ? "codicon-chevron-down"
                  : "codicon-chevron-right"
                : "codicon-file"
            }`}
            aria-hidden="true"
          />
          <span className="ci-tree__name" title={row.name}>
            {row.name}
          </span>
          {/* The kind is the glyph alone: its name repeats the extension the row already shows,
              and the codepage is in the status bar once the asset is open. */}
          {row.type !== null ? (
            <span
              className={`ci-badge ci-badge--${row.type}`}
              title={text.assetType[row.type]}
            >
              <span className={`codicon codicon-${badgeIcon(row.type)}`} aria-hidden="true" />
              <span className="ci-visually-hidden">{text.assetType[row.type]}</span>
            </span>
          ) : null}
          {row.item !== null && row.item.codepage === null ? (
            <span className="ci-badge ci-badge--warn" title={text.explorer.codepageUnknown}>
              <span className="codicon codicon-question" aria-hidden="true" />
              <span className="ci-visually-hidden">{text.explorer.codepageUnknown}</span>
            </span>
          ) : null}
          {row.findingCount > 0 ? (
            <span
              className="ci-badge ci-badge--count"
              aria-label={text.explorer.findingCount(row.findingCount)}
            >
              {row.findingCount}
            </span>
          ) : null}
        </div>
      ))}
    </div>
  );
}
