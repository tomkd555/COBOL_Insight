import { textWorkbench } from "./textWorkbench";
import { textViews } from "./textViews";
import { textGraph } from "./textGraph";
import { textCommands } from "./textCommands";
import { textRules } from "./textRules";
import { textImport } from "./textImport";

/**
 * Every user-visible string in the renderer. The product is Japanese, so the values are Japanese and
 * the keys are English; keeping them all in this catalogue lets a later wording pass edit one place.
 *
 * Rule names, categories and prose are deliberately absent: the engine is their only source and the
 * screens render what `rules --json` returns.
 */
export const text = {
  ...textWorkbench,
  ...textViews,
  ...textGraph,
  ...textCommands,
  ...textRules,
  ...textImport,
} as const;
