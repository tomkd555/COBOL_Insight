import { useEffect, useRef } from "react";
import { type Command } from "./state/commands";
import { SEQUENCE_TIMEOUT_MS, commandAfterPrefix, commandForChord, isModifierKey, isPaletteChord, isSequencePrefix } from "./state/keybindings";

/** The keyboard chords of the shell: Ctrl+K and its second key, and the single-key commands. */
export function useKeyboardChords({
  commands,
  setPaletteOpen,
}: {
  commands: Command[];
  setPaletteOpen: React.Dispatch<React.SetStateAction<boolean>>;
}): void {
// The keyboard chords. They are ignored while typing into a field, except inside the code editor,
// and while a dialog is open. Ctrl+K arms a two-key sequence; the next key completes it or cancels
// it.
const armed = useRef(false);
const armTimer = useRef<number | null>(null);
useEffect(() => {
  const disarm = (): void => {
    armed.current = false;
    if (armTimer.current !== null) {
      window.clearTimeout(armTimer.current);
      armTimer.current = null;
    }
  };
  const arm = (): void => {
    disarm();
    armed.current = true;
    armTimer.current = window.setTimeout(disarm, SEQUENCE_TIMEOUT_MS);
  };
  const runCommand = (id: string): boolean => {
    const command = commands.find((candidate) => candidate.id === id);
    if (command === undefined || !command.when()) {
      return false;
    }
    command.run();
    return true;
  };
  const onKeyDown = (event: globalThis.KeyboardEvent): void => {
    // An open dialog holds the keyboard: a chord would act on the shell behind it.
    if (document.querySelector('[aria-modal="true"]') !== null) {
      disarm();
      return;
    }
    if (armed.current) {
      if (isModifierKey(event)) {
        // Ctrl released and pressed again on the way to the second key. Stay armed.
        return;
      }
      disarm();
      const sequenced = commandAfterPrefix(event);
      if (sequenced !== null) {
        event.preventDefault();
        event.stopPropagation();
        runCommand(sequenced);
        return;
      }
    }
    if (isSequencePrefix(event)) {
      // The code editor has Ctrl+K sequences of its own (its folding commands) and would take the
      // prefix and the key after it. The shell's sequence is the one this product documents, so
      // the two keys stop here; folding from the keyboard is Ctrl+Shift+[ and Ctrl+Shift+].
      event.preventDefault();
      event.stopPropagation();
      arm();
      return;
    }
    if (isPaletteChord(event)) {
      event.preventDefault();
      setPaletteOpen(true);
      return;
    }
    const id = commandForChord(event);
    if (id === null) {
      return;
    }
    // A bound chord is swallowed even when the command does not currently apply, so that the
    // browser's own binding (Ctrl+S, say) never fires behind it.
    event.preventDefault();
    runCommand(id);
  };
  // In the capture phase, so the sequence is seen ahead of the editor the keys are typed into.
  window.addEventListener("keydown", onKeyDown, true);
  // Leaving the window ends the gesture: the second key would land somewhere else entirely.
  window.addEventListener("blur", disarm);
  return () => {
    window.removeEventListener("keydown", onKeyDown, true);
    window.removeEventListener("blur", disarm);
  };
}, [commands]);
}
