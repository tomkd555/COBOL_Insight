/**
 * The words several subjects of the text catalogue share, so each subject reads them from one place.
 */

/** The note under an empty required field. The field's label sits right above it, so it is not repeated. */
export const REQUIRED = "必須です。";

/** The analyses a rule runs under, by the engine's name for each (core/rule/Command.java). */
export const RULE_COMMANDS: Readonly<Record<string, string>> = {
  LINT: "指摘の検出",
  SQL_LINT: "SQLの指摘の検出",
  FIX: "修正案の作成",
};

/** The asset kinds a rule examines, by the engine's name for each. */
export const RULE_TARGETS: Readonly<Record<string, string>> = {
  COBOL: "COBOL",
  COPYBOOK: "コピー句",
  JCL: "JCL",
  BMS: "BMS",
  SQL: "SQLスクリプト",
  EASYTRIEVE: "Easytrieve",
  IMS_DBD: "IMS DBD",
  IMS_PSB: "IMS PSB",
};

/** The labels of the flow kinds, which the source view's legend and the call graph's trace tree share. */
export const PERFORM_LABEL = "PERFORM";
export const GOTO_LABEL = "GO TO";
export const FALLTHROUGH_LABEL = "次の段落";
export const CALL_LABEL = "CALL";
export const TRACE_LABEL = "トレース";
export const SELECT_FOLDER_LABEL = "資産フォルダを開く";
export const lineLabel = (line: number): string => `${line}行目`;

/**
 * What a view drawn from the last scan says while a write waits for the scan after it, and once that
 * scan failed or was stopped. The source pane, the call graph and the COPY expansion share them.
 */
export const STRUCTURE_READING = "保存した内容を読み取っています…";
export const STRUCTURE_UNREAD = "保存した内容は未反映です。";
