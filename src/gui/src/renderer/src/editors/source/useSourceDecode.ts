import { type WorkbenchState, draftOf } from "../../state/workbenchStore";
import type { Load } from "./SourceEditor";
import { useEffect, useRef } from "react";
import { api, errorMessage } from "../../api";
import { rememberDocument } from "../../model/openDocuments";
import { type EditorCodepage } from "../../model/columns";

/** Decodes the asset for the tab, and keeps what the Monaco listeners read current. */
export function useSourceDecode({
  baseDir,
  setLoad,
  tabId,
  path,
  requested,
  dbPath,
  workbenchRef,
  codepage,
}: {
  baseDir: string | null;
  setLoad: React.Dispatch<React.SetStateAction<Load>>;
  tabId: string;
  path: string;
  requested: string;
  dbPath: string | null;
  workbenchRef: React.RefObject<WorkbenchState>;
  codepage: EditorCodepage;
}): { current: React.RefObject<{ codepage: string; detected: boolean; editor: EditorCodepage; }> } {
/* ---------------------------------------------------------------- decode */

useEffect(() => {
  if (baseDir === null) {
    return;
  }
  let cancelled = false;
  setLoad({ status: "loading", tabId });
  api()
    .decode({
      baseDir,
      path,
      // An explicit override wins; otherwise the engine reads the codepage the scan recorded.
      codepage: requested === "" ? undefined : requested,
      db: dbPath ?? undefined,
    })
    .then((result) => {
      if (cancelled) return;
      if (result.error !== "") {
        setLoad({ status: "error", tabId, message: result.error });
        return;
      }
      // A re-decode under an unsaved edit keeps the stamp the edit was made against, so a file
      // changed on disk since then still raises the conflict at save.
      rememberDocument(tabId, path, result, draftOf(workbenchRef.current, tabId) !== null);
      setLoad({ status: "ready", tabId, result });
    })
    .catch((error: unknown) => {
      if (!cancelled) setLoad({ status: "error", tabId, message: errorMessage(error) });
    });
  return () => {
    cancelled = true;
  };
}, [baseDir, path, tabId, requested, dbPath]);

/**
 * What the two Monaco listeners need but cannot read from the closure they were created in. They
 * are registered once, so what changes afterwards reaches them through this ref, which spares
 * tearing the editor down and rebuilding it.
 *
 * It is written by the effect that switches the model and by nothing else, so what the listeners
 * read always describes the tab whose model is on screen. The decoded text is not kept here: it
 * moves on with every save and reload, and openDocuments is where it is up to date.
 */
const current = useRef({ codepage: "", detected: false, editor: codepage });
  return { current };
}
