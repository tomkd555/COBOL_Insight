import { useEffect } from "react";

/** Measures the source body, so the paragraph pane takes what the 80 columns leave. */
export function usePaneWidth({
  bodyRef,
  setBodyWidth,
}: {
  bodyRef: React.RefObject<HTMLDivElement | null>;
  setBodyWidth: React.Dispatch<React.SetStateAction<number>>;
}): void {
/* ---------------------------------------------------------------- the pane beside the code */

useEffect(() => {
  const body = bodyRef.current;
  // jsdom has no ResizeObserver; with no width measured the pane stays out, as on a narrow window.
  if (body === null || typeof ResizeObserver === "undefined") {
    return;
  }
  const observer = new ResizeObserver(() => setBodyWidth(body.clientWidth));
  observer.observe(body);
  setBodyWidth(body.clientWidth);
  return () => observer.disconnect();
}, []);
}
