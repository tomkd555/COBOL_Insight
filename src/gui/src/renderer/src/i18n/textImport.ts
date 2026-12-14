import { REQUIRED } from "./textShared";

/** Importing assets into the folder. */
export const textImport = {
  import: {
    open: "端末から貼り付ける",
    title: "端末からの貼り付け",
    paste: "端末から貼り付けた本文",
    destDir: "保存先フォルダ",
    destDirPlaceholder: "資産フォルダの直下",
    fileName: "ファイル名",
    destDirInvalid:
      '資産フォルダの中のフォルダを指定してください。フォルダ名に、記号 : * ? " < > |、制御文字、先頭と末尾のピリオド、256文字以上の名前、装置名（CON、PRN、AUX、NUL、COM1、LPT1 など。拡張子を付けた名前も同じ）は使えません。',
    fileNamePlaceholder: "例: PGM001.cbl",
    fileNameRequired: REQUIRED,
    fileNameInvalid:
      '記号 \\ / : * ? " < > |、制御文字、先頭と末尾のピリオド、256文字以上の名前、装置名（CON、PRN、AUX、NUL、COM1、LPT1 など。拡張子を付けた名前も同じ）は使えません。',
    destination: (relPath: string): string => `保存先: ${relPath}`,
    columns: "保存する桁",
    columnFrom: "開始桁",
    columnTo: "終了桁",
    columnsInvalid: "終了桁は開始桁以上にしてください。",
    columnsRequired: (least: number, most: number): string =>
      `開始桁と終了桁を${least}〜${most}の数字で入力してください。`,
    kind: "画面の種類",
    kindAuto: "自動",
    kindName: {
      "ispf-edit": "ISPFエディター",
      "ispf-browse": "ISPFブラウズ",
      seu: "SEU",
    },
    kindManual: "桁を指定",
    read: (kind: string, chrome: number, duplicates: number): string =>
      `${kind}の画面として読み取り、本文以外の${chrome}行と重複した${duplicates}行を除きました。`,
    readPlain:
      "端末の画面として読み取れませんでした。指定した桁を保存します。見出し行のない画面は、画面の種類を選ぶと読み取れます。",
    conflicts: (count: number): string =>
      `重なる行で内容の違う行が${count}件あります。後に貼り付けた内容を採用しました。`,
    hidden: (count: number): string =>
      `非表示の${count}行は貼り付けた本文に含まれていません。画面に表示してから貼り付け直してください。`,
    preview: "切り出した本文",
    lineCount: (count: number): string => `${count}行`,
    save: "保存",
    saving: "保存しています…",
    cancel: "キャンセル",
    exists: (relPath: string): string =>
      `「${relPath}」は既にあります。上書きすると、いまの内容は失われます。`,
    saved: (relPath: string, count: number): string =>
      `「${relPath}」を保存しました（${count}行）。`,
    overwrite: "上書き",
  },
} as const;
