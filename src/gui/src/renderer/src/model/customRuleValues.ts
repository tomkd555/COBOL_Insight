/** Reading the members of a definition typed by hand, and the default detection of each kind. */

import type { CustomMatch } from "../../../shared/rulesFile";

/** The default detection of each kind. A new rule and a change of kind both start here. */
export function emptyMatch(kind: CustomMatch["kind"]): CustomMatch {
  switch (kind) {
    case "line":
      return { kind: "line", regex: "", ignoreCase: false, area: "programArea" };
    case "statement":
      return { kind: "statement", verb: [] };
    default:
      return {
        kind: "checked-after",
        after: { verb: "" },
        checks: { dataItem: [] },
        scope: "untilNextMatchingStatement",
        onEveryPath: false,
      };
  }
}

/** The strings of a list a definition holds; a value of another type reads as an empty list. */
export function stringList(value: unknown): string[] {
  return Array.isArray(value) ? value.filter((each): each is string => typeof each === "string") : [];
}

/** The text of a field a definition holds, or the empty text where it holds something else. */
export function textOf(value: unknown): string {
  return typeof value === "string" ? value : "";
}

export function isRecord(value: unknown): value is Record<string, unknown> {
  return value !== null && typeof value === "object" && !Array.isArray(value);
}
