import {
  PERFORM_LABEL,
  GOTO_LABEL,
  FALLTHROUGH_LABEL,
  CALL_LABEL,
  TRACE_LABEL,
  STRUCTURE_READING,
  STRUCTURE_UNREAD,
} from "./textShared";

/** The views of one asset: its source, COPY expansion, transpiled code, saving and fix proposals. */
export const textViews = {
  sourceView: {
    loading: "本文を読み込んでいます…",
    // product-ui: ignore C6 the engine's own sentence carries the cause and the next step, and is rendered on the line beneath this headline.
    error: "本文を表示できませんでした。",
    detected: "自動判別",
    editor: "本文",
    readOnly: "読み取り専用",
    overflow: (bytes: number): string => `この行は${bytes}バイトあり、80桁の記録に収まりません。`,
    pane: "段落",
    paragraphs: "段落一覧",
    trace: TRACE_LABEL,
    peek: "段落の本文",
    reveal: "本文に移動",
    // product-ui: ignore C14 Monaco editor command title, listed in the editor's command list and never drawn as a button.
    peekCommand: "カーソル位置の段落を表示",
    noParagraphs: "段落はありません。",
    flowLoading: "段落の流れを読み込んでいます…",
    // product-ui: ignore C6 the engine's own reason is rendered on the line beneath this headline.
    flowError: "段落の流れを読めませんでした。",
    flowStale: STRUCTURE_READING,
    flowUnread: STRUCTURE_UNREAD,
    rootMissing: "この段落は直近の解析結果にありません。",
    peekHeight: "段落の本文の高さ",
    graphHeight: "トレースの図の高さ",
    truncated: (limit: number): string => `表示は${limit}行までです。`,
    flowCanvas: "トレースの図。キーボードではトレースの一覧から選びます。",
    flowKinds: "線の種別",
    flowKind: {
      PERFORM: PERFORM_LABEL,
      GOTO: GOTO_LABEL,
      FALLTHROUGH: FALLTHROUGH_LABEL,
      CALL: CALL_LABEL,
    },
  },

  copyExpansion: {
    expand: "展開",
    collapse: "折りたたむ",
    toggleLabel: (name: string): string => `${name} の展開`,
    // product-ui: ignore C14 Monaco editor command title, listed in the editor's command list; the checker buckets it as "button" only because the catalog key is literally "action".
    action: "カーソル行のCOPYの展開を切り替える",
    structureReading: STRUCTURE_READING,
    structureUnread: STRUCTURE_UNREAD,
  },

  transpileView: {
    tab: "変換",
    language: "変換先の言語",
    python: "Python",
    java: "Java",
    loading: "変換しています…",
    // product-ui: ignore C6 the engine's own reason is rendered on the line beneath this headline.
    error: "変換結果を取得できませんでした。",
    empty: "この資産の変換結果はありません。",
    noMap: "行の対応が記録されていません。",
    beforeSave: "保存前の内容から変換した結果です。",
  },

  save: {
    savedWithErrors: (path: string, count: number): string =>
      `「${path}」を保存しました。保存時の検証で${count}件の指摘が出ています。`,
    failed: (path: string, reason: string): string =>
      `「${path}」を保存できませんでした。${reason}`,
    checkFailed: (path: string, reason: string): string =>
      `「${path}」を保存しました。保存後の検証を完了できませんでした。${reason}`,
    nothingToSave: "保存していない変更はありません。",
    unsavedRemain: (count: number): string => `${count}件の資産が未保存のままです。`,
    dirtyBeforeFolderChange:
      "保存していない変更があるため、フォルダを開けません。すべて保存するか、変更を破棄してください。",
    conflictTitle: "原本が書き換わっています",
    conflictBody: (path: string): string =>
      `「${path}」は、開いたあとにこのツールの外で書き換わりました。上書きすると、その変更は失われます。再読み込みすると、保存していない変更は失われます。`,
    overwrite: "上書き",
    reload: "再読み込み",
    showDiff: "差分を見る",
    conflictCancel: "キャンセル",
    /** The name of the comparison in the conflict dialog: the original on the left, the draft on the right. */
    compareLabel: "原本 / 編集中",
  },

  fixView: {
    title: "修正案",
    loading: "修正案を作っています…",
    // product-ui: ignore C6 the engine's own reason is rendered on the line beneath this headline.
    error: "修正案を取得できませんでした。",
    empty: "この資産に対する修正案はありません。",
    original: "原本",
    fixed: "修正案",
    apply: "資産フォルダ全体の修正案を書き出す",
    applyWaits: "解析が終わると書き出せます。",
    beforeSave: "保存前の内容から作った修正案です。",
    applied: (dir: string, count: number): string =>
      `「${dir}」へ修正した資産 ${count}件を書き出しました。`,
    exportFailed: (reason: string): string => `修正案を書き出せませんでした。${reason}`,
    outDirInside: "修正案の出力先が資産フォルダの中にあります。設定で出力先を変えてください。",
  },
} as const;
