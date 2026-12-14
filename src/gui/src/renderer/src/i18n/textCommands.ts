import { SELECT_FOLDER_LABEL } from "./textShared";

/** Running the engine, the command palette, modal dialogs and toasts. */
export const textCommands = {
  run: {
    scan: "走査",
    lint: "指摘の検出",
    started: "解析を開始しました。",
    startedScope: (scope: string): string => `解析を開始しました（対象: ${scope}）。`,
    cancelled: "解析を中止しました。",
    stageStarted: (stage: string): string => `${stage}を開始しました。`,
    stageDone: (stage: string, count: number): string => `${stage}を終えました（${count}件）。`,
    stageFailed: (stage: string): string => `${stage}を完了できませんでした。`,
    scanDone: (count: number): string => `走査を終えました（資産 ${count}件）。`,
    stageCancelled: (stage: string): string => `${stage}を中止しました。`,
    noFolder: "先に資産フォルダを開いてください。",
    folderWhileRunning: "解析の実行中はフォルダを開けません。解析が終わってから開いてください。",
    noSelection: "解析する対象をエクスプローラーで選んでください。",
    /** A copybook is analysed through the programs that copy it, so it cannot be a scope of its own. */
    copybookSelection: "コピー句は単独では解析できません。コピー句を使うプログラムを選んでください。",
    engineFailed: "解析エンジンが途中で終了しました。もう一度解析してください。",
    scopeFailed: (scope: string, reason: string): string =>
      `「${scope}」を解析できませんでした。${reason}`,
  },

  palette: {
    label: "コマンドパレット",
    placeholder: "コマンドを入力",
    noMatch: "一致するコマンドがありません。",
  },

  command: {
    categoryFile: "ファイル",
    categoryView: "表示",
    categoryRun: "実行",
    selectFolder: SELECT_FOLDER_LABEL,
    selectFolderAt: (path: string): string => `${SELECT_FOLDER_LABEL}（${path}）`,
    run: "解析",
    runAll: "資産フォルダ全体を解析",
    cancel: "解析を中止",
    toggleSideBar: "サイドバーの表示を切り替える",
    togglePanel: "パネルの表示を切り替える",
    showExplorer: "エクスプローラーを開く",
    showRules: "ルールを開く",
    showProblems: "指摘を開く",
    showOutput: "出力を開く",
    showGraph: "呼び出し関係図を開く",
    showReport: "レポートを開く",
    showSettings: "設定を開く",
    showTranspile: "変換を開く",
    reopenWithEncoding: "文字コードを指定して開き直す",
    closeTab: "タブを閉じる",
    nextTab: "次のタブへ",
    previousTab: "前のタブへ",
    save: "保存",
    saveAll: "すべて保存",
  },

  modal: {
    confirmDiscardTitle: "保存していない変更があります",
    discard: "破棄して閉じる",
    saveAndClose: "保存して閉じる",
    keep: "編集を続ける",
    close: "閉じる",
  },

  toast: {
    close: "通知を閉じる",
  },
} as const;
