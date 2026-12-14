package jp.cobolinsight.frontend.easytrieve;

import jp.cobolinsight.core.easytrieve.EasytrieveStatement;
import jp.cobolinsight.frontend.easytrieve.ProgramParts.ActivityBuilder;
import jp.cobolinsight.frontend.easytrieve.ProgramParts.FileBuilder;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** The access each activity makes of the declared files: read, write, or both, booked as UPDATE. */
final class FileAccessBook {

    private final Map<String, FileBuilder> files;
    private final Map<String, String> fileAccess;

    FileAccessBook(Map<String, FileBuilder> files, Map<String, String> fileAccess) {
        this.files = files;
        this.fileAccess = fileAccess;
    }

    void usePrinter(List<String> words) {
        int at = words.indexOf("PRINTER");
        if (at >= 0 && at + 1 < words.size()) {
            use(words.get(at + 1), "WRITE");
        }
    }

    void deriveFileAccess(List<ActivityBuilder> activities) {
        ActivityBuilder previous = null;
        for (ActivityBuilder each : activities) {
            List<String> words = each.header.words();
            if (each.kind.equals("SORT")) {
                if (words.size() > 1) {
                    use(words.get(1), "READ");
                }
                int to = words.indexOf("TO");
                if (to >= 0 && to + 1 < words.size()) {
                    use(words.get(to + 1), "WRITE");
                }
            } else if (each.kind.equals("JOB")) {
                if (each.input.isEmpty()) {
                    defaultInput(previous).ifPresent(file -> use(file, "READ"));
                }
                each.input.forEach(file -> use(file, "READ"));
            }
            previous = each;
        }
        List<EasytrieveStatement> all = new ArrayList<>();
        activities.forEach(each -> all.addAll(each.build().executableStatements()));
        for (EasytrieveStatement statement : all) {
            String target = statement.word(1);
            switch (statement.keyword()) {
                case "GET", "READ", "POINT", "SEARCH" -> use(target, "READ");
                case "PUT" -> use(target, "WRITE");
                case "WRITE" -> use(target, "UPDATE");
                // DISPLAY file …: the lines go to the named printer file instead of SYSPRINT.
                case "DISPLAY" -> use(target, "WRITE");
                default -> {
                }
            }
        }
        for (FileBuilder file : files.values()) {
            if (file.table && !file.instreamTable) {
                use(file.name, "READ");
            }
        }
    }

    /**
     * The file a JOB with no INPUT reads: the output of the SORT right before it, or else the
     * first file of the library that can be read in sequence.
     */
    private Optional<String> defaultInput(ActivityBuilder previous) {
        if (previous != null && previous.kind.equals("SORT")) {
            List<String> words = previous.header.words();
            int to = words.indexOf("TO");
            if (to >= 0 && to + 1 < words.size()) {
                return Optional.of(words.get(to + 1));
            }
        }
        return files.values().stream()
                .filter(file -> !file.table && !file.organisation.equals("PRINTER")
                        && !file.organisation.equals("PUNCH"))
                .map(file -> file.name).findFirst();
    }

    /** Books one use of a declared file; reading and writing the same file comes to UPDATE. */
    private void use(String fileName, String access) {
        if (!files.containsKey(fileName)) {
            return;
        }
        String booked = fileAccess.get(fileName);
        fileAccess.put(fileName,
                booked == null || booked.equals(access) ? access : "UPDATE");
    }
}
