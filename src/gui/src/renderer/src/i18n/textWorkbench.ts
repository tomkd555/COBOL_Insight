import { SELECT_FOLDER_LABEL, lineLabel } from "./textShared";

/** The workbench around the views: the title bar, side bar, panels, status bar, explorer and problems. */
export const textWorkbench = {
  app: {
    name: "COBOL Insight",
    run: "解析",
    /** What the run button will analyse, named beside it. */
    runTarget: (path: string, kind: "file" | "folder"): string =>
      kind === "folder" ? `解析: ${path}（フォルダ）` : `解析: ${path}`,
    cancel: "中止",
    running: "解析中",
  },

  activity: {
    explorer: "エクスプローラー",
    rules: "ルール",
    label: "アクティビティバー",
  },

  sideBar: {
    explorerTitle: "エクスプローラー",
    rulesTitle: "ルール",
    label: "サイドバー",
    resize: "サイドバーの幅",
  },

  editor: {
    tabs: "エディタータブ",
    close: "閉じる",
    unsaved: "未保存の変更",
    failed: "この画面を表示できませんでした。",
    viewFailed: "この表示を作れませんでした。",
    failedReason: "エラーの内容",
    retry: "もう一度表示",
  },

  panel: {
    label: "パネル",
    problems: "指摘",
    output: "出力",
    resize: "パネルの高さ",
    close: "パネルを閉じる",
  },

  /** The two standing states every view that waits on a folder or a run shows. */
  empty: {
    noFolder: "資産フォルダを開いていません。",
    notAnalysed: "まだ解析していません。",
  },

  status: {
    label: "ステータスバー",
    findings: "指摘",
    unit: "件",
    caret: (line: number, column: number): string => `行 ${line}、列 ${column}`,
    codepageAfterSave: "文字コードは、変更を保存するか破棄したあとで切り替えられます。",
  },

  welcome: {
    selectFolder: SELECT_FOLDER_LABEL,
    shortcutHint: "コマンドパレットを開く",
  },

  explorer: {
    search: "名前で絞り込む",
    searchLabel: "資産の名前で絞り込む",
    typeLabel: "資産の種別で絞り込む",
    tree: "資産ツリー",
    loading: "走査しています…",
    noMatch: "絞り込みに一致する資産がありません。",
    error: "資産一覧を読めませんでした。",
    codepageUnknown: "文字コード不明",
    findingCount: (count: number): string => `指摘 ${count}件`,
  },

  assetType: {
    all: "すべての種別",
    cobol: "COBOL",
    copybook: "コピー句",
    jcl: "JCL",
    bms: "BMS",
    sql: "SQLスクリプト",
    easytrieve: "Easytrieve",
    ims: "IMS（DBD・PSB）",
    other: "その他",
  },

  severity: {
    high: "高",
    medium: "中",
    low: "低",
    warning: "参考",
  },

  problems: {
    title: "指摘",
    loading: "検出しています…",
    noMatch: "絞り込みに一致する指摘がありません。",
    clean: "指摘はありません。",
    error: "指摘を読めませんでした。",
    search: "内容・ルール・資産で絞り込む",
    // product-ui: ignore C14 accessible name of the filter box, read by assistive technology only; it names the three fields it searches.
    searchLabel: "指摘を内容・ルール・資産で絞り込む",
    hidden: (count: number): string => `しきい値未満の指摘 ${count}件を表示していません。`,
    staleRules: "一覧は変更前のルールによる結果です。",
    columnSeverity: "重大度",
    columnRule: "ルール",
    columnMessage: "内容",
    columnFile: "資産",
    columnLine: "行",
    openInGraph: (file: string): string => `${file} を呼び出し関係図で開く`,
    /** Kept as the accessible name of the list of related lines; the visible heading is gone. */
    detailRelated: "関係する行",
    detailRule: "ルールの説明を開く",
    showFix: "修正案を開く",
    line: lineLabel,
    jumpTo: (file: string, line: number): string => `${file} の${line}行目へ`,
  },

  /**
   * The engine's own finding ids. They are diagnostics of the analysis itself, so the catalogue
   * of rules does not list them and their names live here.
   */
  diagnostic: {
    "parse-failure": "構文解析の失敗",
    "decode-failure": "復号の失敗",
    "jcl-syntax": "読み取れなかったJCL文",
    "jcl-directive": "読み飛ばした指示行",
    "sql-syntax": "読み切れなかったSQL文",
  },

  output: {
    title: "出力",
    clear: "ログを消去",
  },
} as const;
