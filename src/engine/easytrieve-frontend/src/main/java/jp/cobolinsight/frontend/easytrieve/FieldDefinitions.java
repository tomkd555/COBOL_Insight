package jp.cobolinsight.frontend.easytrieve;

import jp.cobolinsight.core.easytrieve.EasytrieveField;
import jp.cobolinsight.core.source.SourcePosition;
import jp.cobolinsight.frontend.easytrieve.ProgramParts.FileBuilder;

import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static jp.cobolinsight.frontend.easytrieve.ProgramBuilder.FIELD_TYPES;
import static jp.cobolinsight.frontend.easytrieve.ProgramBuilder.NUMBER;

/** The field definitions of the library: where each field starts, its size, and the record it belongs to. */
final class FieldDefinitions {

    private final Map<String, EasytrieveField> fieldsByName;
    private final Map<String, FileBuilder> files;
    private final List<EasytrieveField> working;
    private final Deque<StatementReader> readers;

    FieldDefinitions(Map<String, EasytrieveField> fieldsByName, Map<String, FileBuilder> files,
            List<EasytrieveField> working, Deque<StatementReader> readers) {
        this.fieldsByName = fieldsByName;
        this.files = files;
        this.working = working;
        this.readers = readers;
    }

    boolean isLocation(String word) {
        return NUMBER.matcher(word).matches() || word.equals("*") || word.equals("W")
                || word.equals("S") || fieldsByName.containsKey(word);
    }

    /** {@code name location [length type [decimals]] [OCCURS n] [VALUE v] …}. */
    void defineField(List<String> words, StatementReader.Raw raw, FileBuilder currentFile) {
        if (words.size() < 2) {
            return;
        }
        String fieldName = words.get(0);
        String location = words.get(1);
        int at = 2;
        FileBuilder owner = currentFile;
        Optional<Integer> start = Optional.empty();
        boolean workingStorage = false;
        if (NUMBER.matcher(location).matches()) {
            start = Optional.of(Integer.parseInt(location));
        } else if (location.equals("*")) {
            int offset = 0;
            if (at < words.size() && words.get(at).equals("+") && at + 1 < words.size()
                    && NUMBER.matcher(words.get(at + 1)).matches()) {
                offset = Integer.parseInt(words.get(at + 1));
                at += 2;
            } else if (at < words.size() && words.get(at).matches("\\+\\d+")
                    && at + 1 < words.size() && NUMBER.matcher(words.get(at + 1)).matches()) {
                // "* +4 6 N": the signed word is the offset only while a length follows it.
                offset = Integer.parseInt(words.get(at).substring(1));
                at++;
            }
            start = owner == null ? Optional.empty() : Optional.of(owner.nextFree + offset);
        } else if (location.equals("W") || location.equals("S")) {
            workingStorage = true;
        } else {
            // An overlay: the field starts where the named one does, in the same record.
            EasytrieveField base = fieldsByName.get(location);
            if (base == null) {
                return;
            }
            int offset = 0;
            if (at < words.size() && words.get(at).matches("\\+\\d+")) {
                offset = Integer.parseInt(words.get(at).substring(1));
                at++;
            } else if (at + 1 < words.size() && words.get(at).equals("+")
                    && NUMBER.matcher(words.get(at + 1)).matches()) {
                offset = Integer.parseInt(words.get(at + 1));
                at += 2;
            }
            int shift = offset;
            start = base.start().map(position -> position + shift);
            workingStorage = base.working();
            owner = base.working() ? null : files.get(base.file());
        }
        if (owner == null) {
            workingStorage = true;
        }
        Optional<Integer> length = Optional.empty();
        String type = "";
        int decimals = 0;
        if (at < words.size() && NUMBER.matcher(words.get(at)).matches()) {
            length = Optional.of(Integer.parseInt(words.get(at)));
            at++;
            if (at < words.size() && FIELD_TYPES.contains(words.get(at))) {
                type = words.get(at);
                at++;
                if (at < words.size() && NUMBER.matcher(words.get(at)).matches()) {
                    decimals = Integer.parseInt(words.get(at));
                    at++;
                }
            }
        }
        int occurs = occursOf(words, at);
        boolean hasValue = words.subList(at, words.size()).contains("VALUE");
        EasytrieveField field = new EasytrieveField(fieldName,
                workingStorage ? "" : owner.name, location,
                workingStorage ? Optional.empty() : start, length, type, decimals, occurs,
                hasValue, new SourcePosition(raw.file(), raw.line(), 1,
                        SourcePosition.UNKNOWN_BYTE_OFFSET));
        fieldsByName.put(fieldName, field);
        if (workingStorage) {
            working.add(field);
            return;
        }
        addToRecord(owner, field, location);
    }

    /** The OCCURS count written after the size, 1 when there is none; the last one written counts. */
    private static int occursOf(List<String> words, int at) {
        int occurs = 1;
        for (int i = at; i < words.size(); i++) {
            if (words.get(i).equals("OCCURS") && i + 1 < words.size()
                    && NUMBER.matcher(words.get(i + 1)).matches()) {
                occurs = Integer.parseInt(words.get(i + 1));
            }
        }
        return occurs;
    }

    /** Adds a field to its file's record, past which the next {@code *} field starts. */
    private void addToRecord(FileBuilder owner, EasytrieveField field, String location) {
        owner.fields.add(field);
        if (NUMBER.matcher(location).matches() || location.equals("*")) {
            if (field.end().isPresent()) {
                owner.nextFree = field.end().get() + 1;
            }
        }
        if (owner.instreamTable && !owner.rowsSkipped && hasField(owner, "ARG")
                && hasField(owner, "DESC") && !readers.isEmpty()) {
            // The rows of an in-stream table follow its two fields and are not statements.
            owner.rowsSkipped = true;
            readers.peek().linesUntil("ENDTABLE");
        }
    }

    private static boolean hasField(FileBuilder file, String fieldName) {
        return file.fields.stream().anyMatch(field -> field.name().equals(fieldName));
    }

    /** {@code COPY file}: the fields of another file, defined again in the current one. */
    void copyFields(List<String> words, FileBuilder currentFile) {
        if (currentFile == null || words.size() < 2) {
            return;
        }
        FileBuilder from = files.get(words.get(1));
        if (from == null || from == currentFile) {
            return;
        }
        for (EasytrieveField field : from.fields) {
            currentFile.fields.add(new EasytrieveField(field.name(), currentFile.name,
                    field.location(), field.start(), field.length(), field.type(),
                    field.decimals(), field.occurs(), field.hasValue(), field.position()));
        }
        currentFile.nextFree = Math.max(currentFile.nextFree, from.nextFree);
    }
}
