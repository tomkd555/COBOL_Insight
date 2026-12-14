package jp.cobolinsight.frontend.easytrieve;

import jp.cobolinsight.core.source.SourcePosition;
import jp.cobolinsight.core.source.SourceRange;

import java.util.ArrayList;
import java.util.List;

import static jp.cobolinsight.frontend.easytrieve.ProgramBuilder.BLOCK_BRANCHES;
import static jp.cobolinsight.frontend.easytrieve.ProgramBuilder.BLOCK_CLOSERS;

/** Reads the words of one statement: parentheses, a JOB's INPUT files, a procedure head and the range. */
final class StatementWords {

    private StatementWords() {
    }

    /** A name that may stand in front of PROC: any single word that is not a block keyword. */
    static boolean isProcedureHead(String word) {
        return !BLOCK_CLOSERS.contains(word) && !BLOCK_BRANCHES.contains(word)
                && !word.equals("PROC") && !word.equals("STOP") && !word.equals("END-PROC");
    }

    static int matchingParenthesis(List<String> words, int open) {
        int level = 0;
        for (int i = open; i < words.size(); i++) {
            if (words.get(i).equals("(")) {
                level++;
            } else if (words.get(i).equals(")") && --level == 0) {
                return i;
            }
        }
        return words.size() - 1;
    }

    /** The files of {@code INPUT}: one name, NULL, SQL, or a parenthesised list with KEYs. */
    static List<String> jobInput(List<String> words) {
        int at = words.indexOf("INPUT");
        if (at < 0 || at + 1 >= words.size()) {
            return List.of();
        }
        if (!words.get(at + 1).equals("(")) {
            return List.of(words.get(at + 1));
        }
        List<String> names = new ArrayList<>();
        int close = matchingParenthesis(words, at + 1);
        for (int i = at + 2; i < close; i++) {
            String word = words.get(i);
            if (word.equals("KEY")) {
                // KEY field, or KEY (field …): neither is a file.
                i = i + 1 < close && words.get(i + 1).equals("(")
                        ? matchingParenthesis(words, i + 1) : i + 1;
            } else if (!word.equals("(") && !word.equals(")")) {
                names.add(word);
            }
        }
        return names;
    }

    static SourceRange rangeOf(StatementReader.Raw raw) {
        return new SourceRange(
                new SourcePosition(raw.file(), raw.line(), 1,
                        SourcePosition.UNKNOWN_BYTE_OFFSET),
                new SourcePosition(raw.file(), raw.endLine(), 1,
                        SourcePosition.UNKNOWN_BYTE_OFFSET));
    }
}
