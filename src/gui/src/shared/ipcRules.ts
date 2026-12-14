/** The rule catalogue the engine lists and the validation of a rules file. */

/* ------------------------------------------------------------------ rules */

/** One rule's metadata and prose. The engine is the only source of these; the GUI stores none. */
export interface RuleCatalogEntry {
  id: string;
  name: string;
  /** What goes wrong in production when the finding is left alone (異常終了, データ不整合, …). */
  category: string;
  /** The language or middleware the rule is about, as the engine names it (COBOL, JCL, Db2, …). */
  technology: string;
  /** How the defect shows itself in production (an abend code, an SQLCODE); empty when it has none. */
  symptom: string;
  /** Engine severity (HIGH/MEDIUM/LOW/ADVISORY). */
  severity: string;
  /** Whether the rule can produce a fix diff. */
  hasFix: boolean;
  /** Built-in or user-defined. */
  source: "builtin" | "user";
  /** Whether the rule is in effect, given the rule configuration file. */
  enabled: boolean;
  /** Which subcommands run this rule (lint, sql-lint, ...). */
  commands: string[];
  /** Which asset kinds the rule inspects (COBOL/COPYBOOK/JCL/BMS/SQL/EASYTRIEVE/IMS_DBD/IMS_PSB). */
  targets: string[];
  /** What it detects. */
  summary: string;
  /** Why it matters. */
  rationale: string;
  /** How it detects, exclusions included. */
  detection: string;
  /** How to fix it. */
  remedy: string;
  /** An offending example; empty when none can be written. */
  badExample: string;
  /** The corrected example; empty when none can be written. */
  goodExample: string;
}

/** The rule listing. A malformed definition does not suppress the list; it lands in ruleErrors. */
export interface RuleCatalog {
  rules: RuleCatalogEntry[];
  /** Problems the engine found in the rule configuration file (bad definitions, unknown ids). */
  ruleErrors: string[];
}

/** The outcome of validating raw rule-file text without committing it. */
export interface RulesValidation {
  ok: boolean;
  errors: string[];
  /** The catalog the engine produced from the candidate text, or null when it could not parse it. */
  parsed: RuleCatalog | null;
}
