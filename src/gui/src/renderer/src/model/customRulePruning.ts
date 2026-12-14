import type { CustomRule } from "../../../shared/rulesFile";
import { emptyMatch, isRecord } from "./customRuleValues";

/**
 * A definition the form edited, as the form means it: the optional fields left blank or null are
 * dropped, the texts of lists are trimmed, and a detection of a known kind has its defaults filled
 * in. Every other member is written as it stands: the engine is the validator, and a value coerced
 * here would be a rule rewritten into one that means something else (shared/rulesFile.ts).
 *
 * Writing the empty optionals out would not be harmless: an empty `excludeRegex` matches every line
 * and would silence the rule entirely, and an empty optional string is not always read as "use the
 * default".
 */
export function pruned(rule: CustomRule): CustomRule {
  const source: Readonly<Record<string, unknown>> = { ...rule };
  const result: Record<string, unknown> = { id: source["id"], name: source["name"] };
  putText(result, "category", source["category"]);
  putText(result, "severity", source["severity"]);
  putList(result, "targets", source["targets"]);
  putList(result, "commands", source["commands"]);
  result["message"] = source["message"];
  putText(result, "summary", source["summary"]);
  putText(result, "rationale", source["rationale"]);
  putText(result, "remedy", source["remedy"]);
  result["match"] = prunedMatch(source["match"]);
  copyOthers(result, source, KNOWN_MEMBERS);
  // aislop-ignore-next-line ai-slop/double-type-assertion -- the object is built from unvalidated JSON members, so the type system cannot express CustomRule here
  return result as unknown as CustomRule;
}

/** The members of a definition the form has a field for. */
const KNOWN_MEMBERS: readonly string[] = [
  "id",
  "name",
  "category",
  "severity",
  "targets",
  "commands",
  "message",
  "summary",
  "rationale",
  "remedy",
  "match",
];

/** Carries across every member the caller did not write itself: the author's, or a newer engine's. */
function copyOthers(
  target: Record<string, unknown>,
  source: Record<string, unknown>,
  written: readonly string[],
): void {
  for (const [key, value] of Object.entries(source)) {
    if (!written.includes(key)) {
      // Defined, since assigning to a member named `__proto__` would set the prototype.
      Object.defineProperty(target, key, { value, enumerable: true, writable: true, configurable: true });
    }
  }
}

function prunedMatch(written: unknown): unknown {
  if (written === undefined || written === null) {
    return prunedMatch(emptyMatch("line"));
  }
  if (!isRecord(written)) {
    return written;
  }
  if (written["kind"] === "line") {
    const result: Record<string, unknown> = {
      kind: "line",
      regex: written["regex"] ?? "",
      ignoreCase: written["ignoreCase"] ?? false,
      area: written["area"] ?? "programArea",
    };
    putText(result, "excludeRegex", written["excludeRegex"]);
    copyOthers(result, written, ["kind", "regex", "ignoreCase", "area", "excludeRegex"]);
    return result;
  }
  if (written["kind"] === "statement") {
    const result: Record<string, unknown> = {
      kind: "statement",
      verb: listAsWritten(written["verb"] ?? []),
    };
    putList(result, "missingClause", written["missingClause"]);
    putText(result, "inParagraph", written["inParagraph"]);
    copyOthers(result, written, ["kind", "verb", "missingClause", "inParagraph"]);
    return result;
  }
  if (written["kind"] === "checked-after") {
    const result: Record<string, unknown> = {
      kind: "checked-after",
      after: prunedAfter(written["after"]),
      checks: prunedChecks(written["checks"]),
      scope: written["scope"] ?? "untilNextMatchingStatement",
      onEveryPath: written["onEveryPath"] ?? false,
    };
    copyOthers(result, written, ["kind", "after", "checks", "scope", "onEveryPath"]);
    return result;
  }
  return written;
}

function prunedAfter(written: unknown): unknown {
  if (written === undefined || written === null) {
    return { verb: "" };
  }
  if (!isRecord(written)) {
    return written;
  }
  const result: Record<string, unknown> = { verb: written["verb"] ?? "" };
  putText(result, "textRegex", written["textRegex"]);
  copyOthers(result, written, ["verb", "textRegex"]);
  return result;
}

function prunedChecks(written: unknown): unknown {
  if (written === undefined || written === null) {
    return { dataItem: [] };
  }
  if (!isRecord(written)) {
    return written;
  }
  const result: Record<string, unknown> = { dataItem: listAsWritten(written["dataItem"] ?? []) };
  copyOthers(result, written, ["dataItem"]);
  return result;
}

/**
 * Writes an optional member. Blank text and null are left out; a value of any other type is the
 * author's and is written as it stands, for the engine to judge.
 */
function putText(target: Record<string, unknown>, key: string, value: unknown): void {
  if (typeof value === "string" ? value.trim() !== "" : value !== undefined && value !== null) {
    target[key] = value;
  }
}

/**
 * Writes an optional list. An empty list and null are left out; a value of another type is written
 * as it stands.
 */
function putList(target: Record<string, unknown>, key: string, value: unknown): void {
  const written = listAsWritten(value);
  if (Array.isArray(written) ? written.length > 0 : written !== undefined && written !== null) {
    target[key] = written;
  }
}

/**
 * A list with its texts trimmed and its blank ones gone, an element of another type left as it
 * stands; a value of another type comes back as it stands.
 */
function listAsWritten(value: unknown): unknown {
  if (!Array.isArray(value)) {
    return value;
  }
  return value
    .map((element: unknown) => (typeof element === "string" ? element.trim() : element))
    .filter((element) => element !== "");
}
