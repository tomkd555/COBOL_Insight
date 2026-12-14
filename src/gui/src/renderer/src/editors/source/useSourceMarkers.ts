import {
  type EditorMarker,
  MARKER_OWNER,
  findingMarkers,
  glyphClassOf,
  overflowMarkers,
  reparseMarkers,
} from "../../model/markers";
import { type ProjectState, artifactItems } from "../../state/projectStore";
import { useEffect, useMemo } from "react";
import type * as monacoApi from "monaco-editor/editor/editor.api";
import { text } from "../../i18n/text";
import { type EditorCodepage } from "../../model/columns";
import { ruleOf } from "../../model/ruleIndex";
import { monacoEditor } from "../../vendor/monacoEditor";

/** Sets one owner's markers, leaving the other owners' in place. */
function applyMarkers(
  editor: monacoApi.editor.IStandaloneCodeEditor | null,
  owner: string,
  markers: readonly EditorMarker[],
): void {
  const model = editor?.getModel() ?? null;
  if (model === null) {
    return;
  }
  monacoEditor().editor.setModelMarkers(model, owner, [...markers]);
}

/** The findings of the asset as markers and glyphs, and the reparse findings of its last save. */
export function useSourceMarkers({
  project,
  path,
  editorRef,
  glyphsRef,
  tabId,
  modelText,
  codepage,
  boundaries,
}: {
  project: ProjectState;
  path: string;
  editorRef: React.RefObject<monacoApi.editor.IStandaloneCodeEditor | null>;
  glyphsRef: React.RefObject<monacoApi.editor.IEditorDecorationsCollection | null>;
  tabId: string;
  modelText: string;
  codepage: EditorCodepage;
  boundaries: readonly (readonly [number, number, number, number])[];
}): void {
/* ---------------------------------------------------------------- markers */

const findings = useMemo(
  () => [...artifactItems(project.findings), ...artifactItems(project.sqlFindings)],
  [project.findings, project.sqlFindings],
);

const sarif = useMemo(
  () => findingMarkers(findings, path, project.rules),
  [findings, path, project.rules],
);

useEffect(() => {
  applyMarkers(editorRef.current, MARKER_OWNER.sarif, sarif);
  const glyphs = glyphsRef.current;
  const editor = editorRef.current;
  if (glyphs === null || editor === null || editor.getModel() === null) {
    return;
  }
  const monaco = monacoEditor();
  glyphs.set(
    findings
      .filter((finding) => finding.file === path)
      .map((finding) => {
        const severity = ruleOf(project.rules, finding.ruleId, finding.level).severity;
        return {
          range: new monaco.Range(finding.startLine, 1, finding.startLine, 1),
          options: {
            glyphMarginClassName: glyphClassOf(severity),
            // The margin marks the severity by colour alone, which a reader who does not see colour
            // cannot read; the hover says which severity it is.
            glyphMarginHoverMessage: {
              value: `**${text.severity[severity]}** ${finding.message}`,
            },
          },
        };
      }),
  );
}, [sarif, findings, path, project.rules, tabId, modelText]);

useEffect(() => {
  applyMarkers(
    editorRef.current,
    MARKER_OWNER.save,
    reparseMarkers(
      project.saveFindings
        .filter((finding) => finding.file === path)
        .map((finding) => ({ line: finding.startLine, message: finding.message })),
    ),
  );
}, [project.saveFindings, path, tabId]);

useEffect(() => {
  const model = editorRef.current?.getModel() ?? null;
  if (model === null) {
    return;
  }
  applyMarkers(
    editorRef.current,
    MARKER_OWNER.format,
    overflowMarkers(model.getLinesContent(), codepage, text.sourceView.overflow),
  );
}, [boundaries, codepage, tabId]);
}
