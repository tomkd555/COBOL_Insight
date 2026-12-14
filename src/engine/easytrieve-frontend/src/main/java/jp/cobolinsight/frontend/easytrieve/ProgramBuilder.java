package jp.cobolinsight.frontend.easytrieve;

import jp.cobolinsight.core.easytrieve.EasytrieveField;
import jp.cobolinsight.core.easytrieve.EasytrieveProcedure;
import jp.cobolinsight.core.easytrieve.EasytrieveProgram;
import jp.cobolinsight.core.easytrieve.EasytrieveStatement;
import jp.cobolinsight.core.source.SourcePosition;
import jp.cobolinsight.frontend.easytrieve.EasytrieveSourceParser.MacroResolver;
import jp.cobolinsight.frontend.easytrieve.EasytrieveSourceParser.SourceLine;
import jp.cobolinsight.frontend.easytrieve.ProgramParts.ActivityBuilder;
import jp.cobolinsight.frontend.easytrieve.ProgramParts.FileBuilder;
import jp.cobolinsight.frontend.easytrieve.ProgramParts.ProcedureBuilder;
import jp.cobolinsight.frontend.easytrieve.ProgramParts.ReportBuilder;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static jp.cobolinsight.frontend.easytrieve.MacroText.substituted;
import static jp.cobolinsight.frontend.easytrieve.StatementWords.isProcedureHead;
import static jp.cobolinsight.frontend.easytrieve.StatementWords.jobInput;
import static jp.cobolinsight.frontend.easytrieve.StatementWords.matchingParenthesis;
import static jp.cobolinsight.frontend.easytrieve.StatementWords.rangeOf;

/** Reads the statements of one program, in order, into the parts of its model. */
final class ProgramBuilder {

    /** How deep one macro may invoke another before the expansion is given up as a loop. */
    private static final int MAX_MACRO_DEPTH = 10;

    private static final Set<String> ACTIVITIES = Set.of("JOB", "SORT", "PROGRAM", "SCREEN");

    /** The words that open a statement of the library section and so cannot be a field name. */
    private static final Set<String> LIBRARY_KEYWORDS = Set.of("FILE", "DEFINE", "PARM", "COPY",
            "SQL", "MACRO", "MSTART", "MEND", "DECLARE", "RECORD", "ELEMENT", "LOGICAL-RECORD",
            "IDD", "DLI", "IDMS", "ENDTABLE", "PUSH", "POP", "LIST", "NEWPAGE", "SKIP", "TITLE");

    private static final Set<String> ORGANISATIONS = Set.of("VS", "IS", "SQL", "DLI", "IDMS",
            "VIRTUAL", "PRINTER", "PUNCH", "CARD");

    private static final Set<String> RECORD_FORMATS =
            Set.of("F", "V", "U", "FB", "VB", "VBS", "FBA", "VBA", "FBM", "VBM");

    static final Set<String> FIELD_TYPES = Set.of("A", "N", "P", "B", "U", "K", "M", "I");

    private static final Set<String> BLOCK_OPENERS = Set.of("IF", "DO", "CASE");
    static final Set<String> BLOCK_CLOSERS = Set.of("END-IF", "END-DO", "END-CASE");
    static final Set<String> BLOCK_BRANCHES =
            Set.of("ELSE", "ELSE-IF", "ELSEIF", "WHEN", "OTHERWISE");

    static final Pattern NUMBER = Pattern.compile("\\d+");

    private final String name;
    private final String sourceFile;
    private final Optional<EasytrieveProgram.Host> host;
    private final MacroResolver macros;

    private final Deque<StatementReader> readers = new ArrayDeque<>();
    private final Deque<String> expanding = new ArrayDeque<>();
    private final Map<String, List<SourceLine>> instreamMacros = new LinkedHashMap<>();

    private boolean macroMember;
    private boolean catalogFields;
    private final List<EasytrieveStatement> parms = new ArrayList<>();
    private final Map<String, FileBuilder> files = new LinkedHashMap<>();
    private final List<EasytrieveField> working = new ArrayList<>();
    private final Map<String, EasytrieveField> fieldsByName = new LinkedHashMap<>();
    private final List<ActivityBuilder> activities = new ArrayList<>();
    private final List<EasytrieveProgram.SqlBlock> sql = new ArrayList<>();
    private final List<EasytrieveProgram.Call> calls = new ArrayList<>();
    private final List<EasytrieveProgram.MacroUse> macroUses = new ArrayList<>();
    private final Map<String, String> fileAccess = new LinkedHashMap<>();
    private final FieldDefinitions fieldDefinitions =
            new FieldDefinitions(fieldsByName, files, working, readers);
    private final FileAccessBook fileAccessBook = new FileAccessBook(files, fileAccess);

    private FileBuilder currentFile;
    private ActivityBuilder activity;
    private ReportBuilder report;
    private ProcedureBuilder procedure;
    private int depth;
    private SourcePosition firstPosition;

    ProgramBuilder(String name, String sourceFile, Optional<EasytrieveProgram.Host> host,
            MacroResolver macros) {
        this.name = name;
        this.sourceFile = sourceFile;
        this.host = host;
        this.macros = macros;
    }

    EasytrieveProgram build(List<SourceLine> lines) {
        readers.push(new StatementReader(lines));
        for (StatementReader.Raw raw = next(); raw != null; raw = next()) {
            if (firstPosition == null) {
                firstPosition = new SourcePosition(raw.file(), raw.line(), 1,
                        SourcePosition.UNKNOWN_BYTE_OFFSET);
            }
            read(raw);
        }
        closeProcedure();
        fileAccessBook.deriveFileAccess(activities);
        return new EasytrieveProgram(name, sourceFile, macroMember, host, parms,
                files.values().stream().map(FileBuilder::build).toList(), working,
                activities.stream().map(ActivityBuilder::build).toList(), sql, calls,
                macroUses, fileAccess, catalogFields,
                firstPosition == null ? SourcePosition.fileStart(sourceFile) : firstPosition);
    }

    /** The next statement of the innermost source being read, a finished macro popped off. */
    private StatementReader.Raw next() {
        while (!readers.isEmpty()) {
            StatementReader.Raw raw = readers.peek().next();
            if (raw != null) {
                return raw;
            }
            readers.pop();
            if (!expanding.isEmpty()) {
                expanding.pop();
            }
        }
        return null;
    }

    private void read(StatementReader.Raw raw) {
        List<String> words = raw.words();
        String keyword = words.get(0);
        if (keyword.startsWith("%") && keyword.length() > 1) {
            expandMacro(raw);
            return;
        }
        if (keyword.equals("MSTART")) {
            // The body is data until MEND: its parameters are not yet substituted.
            List<SourceLine> body = readers.peek().linesUntil("MEND");
            if (words.size() > 1) {
                instreamMacros.put(words.get(1), body);
            }
            return;
        }
        if (keyword.equals("MACRO") && activities.isEmpty() && files.isEmpty()
                && working.isEmpty() && parms.isEmpty()) {
            macroMember = expanding.isEmpty();
            return;
        }
        if (keyword.equals("MEND")) {
            return;
        }
        if (words.size() == 1 && isProcedureHead(keyword)) {
            StatementReader.Raw following = readers.peek().peek();
            if (following != null && following.words().get(0).equals("PROC")) {
                readers.peek().next();
                closeProcedure();
                procedure = new ProcedureBuilder(keyword, new SourcePosition(raw.file(),
                        raw.line(), 1, SourcePosition.UNKNOWN_BYTE_OFFSET));
                depth = 0;
                return;
            }
        }
        if (keyword.equals("END-PROC")) {
            closeProcedure();
            return;
        }
        if (ACTIVITIES.contains(keyword) && procedure == null && !isFieldDefinition(words)) {
            openActivity(raw);
            return;
        }
        if (keyword.equals("REPORT") && activity != null && procedure == null) {
            report = new ReportBuilder(words.size() > 1 ? words.get(1) : "REPORT",
                    statement(raw, 0));
            activity.reports.add(report);
            fileAccessBook.usePrinter(words);
            return;
        }
        if (activity == null) {
            readLibrary(raw);
            return;
        }
        readExecutable(raw);
    }

    /** {@code JOB 1 8 A}: a field that happens to be named like an activity. */
    private boolean isFieldDefinition(List<String> words) {
        return activities.isEmpty() && words.size() >= 4 && fieldDefinitions.isLocation(words.get(1))
                && NUMBER.matcher(words.get(2)).matches() && FIELD_TYPES.contains(words.get(3));
    }

    private void readLibrary(StatementReader.Raw raw) {
        List<String> words = raw.words();
        String keyword = words.get(0);
        switch (keyword) {
            case "PARM" -> parms.add(statement(raw, 0));
            case "FILE" -> openFile(raw);
            case "DEFINE" -> fieldDefinitions.defineField(words.subList(1, words.size()), raw, currentFile);
            case "COPY" -> fieldDefinitions.copyFields(words, currentFile);
            case "SQL" -> readSql(raw);
            default -> {
                if (!LIBRARY_KEYWORDS.contains(keyword) && words.size() >= 2
                        && fieldDefinitions.isLocation(words.get(1))) {
                    fieldDefinitions.defineField(words, raw, currentFile);
                }
            }
        }
    }

    private void openFile(StatementReader.Raw raw) {
        List<String> words = raw.words();
        if (words.size() < 2) {
            return;
        }
        FileBuilder file = new FileBuilder(words.get(1));
        file.position = new SourcePosition(raw.file(), raw.line(), 1,
                SourcePosition.UNKNOWN_BYTE_OFFSET);
        file.options = List.copyOf(words.subList(2, words.size()));
        boolean organised = false;
        for (int i = 2; i < words.size(); i++) {
            String word = words.get(i);
            if (!organised && ORGANISATIONS.contains(word)) {
                file.organisation = switch (word) {
                    case "VS" -> "VSAM";
                    case "IS" -> "ISAM";
                    default -> word;
                };
                organised = true;
                if (word.equals("SQL")) {
                    i = readSqlFile(file, raw, words, i);
                }
            } else if (RECORD_FORMATS.contains(word) && i + 1 < words.size()
                    && words.get(i + 1).equals("(")) {
                file.recordFormat = Optional.of(word);
                if (i + 2 < words.size() && NUMBER.matcher(words.get(i + 2)).matches()) {
                    file.recordLength = Optional.of(Integer.parseInt(words.get(i + 2)));
                }
            } else if (word.equals("TABLE")) {
                file.table = true;
                String following = i + 1 < words.size() ? words.get(i + 1) : "";
                if (following.equals("INSTREAM")) {
                    file.instreamTable = true;
                } else if (NUMBER.matcher(following).matches()) {
                    file.tableEntries = Optional.of(Integer.parseInt(following));
                }
            }
        }
        files.put(file.name, file);
        currentFile = file;
    }

    /**
     * {@code FILE name SQL (…)}: a full select, which is read as SQL, or the tables the file
     * stands for. Returns the index of the closing parenthesis.
     */
    private int readSqlFile(FileBuilder file, StatementReader.Raw raw, List<String> words,
            int at) {
        if (at + 1 >= words.size() || !words.get(at + 1).equals("(")) {
            return at;
        }
        int close = matchingParenthesis(words, at + 1);
        List<String> inside = words.subList(at + 2, close);
        if (!inside.isEmpty() && inside.get(0).equals("SELECT")) {
            int open = raw.text().indexOf('(');
            int end = raw.text().lastIndexOf(')');
            if (open >= 0 && end > open) {
                sql.add(new EasytrieveProgram.SqlBlock(
                        raw.text().substring(open + 1, end).strip(), rangeOf(raw)));
            }
        } else {
            for (String word : inside) {
                if (!word.equals("(") && !word.equals(")")) {
                    file.tables.add(word);
                }
            }
        }
        return close;
    }

    private void openActivity(StatementReader.Raw raw) {
        closeProcedure();
        EasytrieveStatement header = statement(raw, 0);
        activity = new ActivityBuilder(header.keyword(), header);
        activities.add(activity);
        report = null;
        currentFile = null;
        depth = 0;
        List<String> words = raw.words();
        int nameAt = words.indexOf("NAME");
        if (nameAt >= 0 && nameAt + 1 < words.size()) {
            activity.name = Optional.of(words.get(nameAt + 1));
        }
        if (header.keyword().equals("JOB")) {
            activity.input = jobInput(words);
        } else if (header.keyword().equals("SORT") && words.size() > 1) {
            activity.input = List.of(words.get(1));
        }
    }

    private void readExecutable(StatementReader.Raw raw) {
        List<String> words = raw.words();
        String keyword = words.get(0);
        if (BLOCK_CLOSERS.contains(keyword) && depth > 0) {
            depth--;
        }
        int at = BLOCK_BRANCHES.contains(keyword) ? Math.max(0, depth - 1) : depth;
        EasytrieveStatement statement = statement(raw, at);
        if (BLOCK_OPENERS.contains(keyword)) {
            depth++;
        }
        switch (keyword) {
            case "DEFINE" -> fieldDefinitions.defineField(words.subList(1, words.size()), raw, currentFile);
            case "SQL" -> readSql(raw);
            case "CALL", "LINK", "TRANSFER" -> readCall(raw);
            default -> {
            }
        }
        if (procedure != null) {
            procedure.statements.add(statement);
        } else if (report != null) {
            report.statements.add(statement);
        } else {
            activity.statements.add(statement);
        }
    }

    private void closeProcedure() {
        if (procedure == null) {
            return;
        }
        EasytrieveProcedure built = procedure.build();
        if (report != null) {
            report.procedures.add(built);
        } else if (activity != null) {
            activity.procedures.add(built);
        }
        procedure = null;
        depth = 0;
    }

    private void readCall(StatementReader.Raw raw) {
        List<String> words = raw.words();
        if (words.size() < 2) {
            return;
        }
        String target = words.get(1);
        boolean quoted = target.startsWith("'");
        if (quoted) {
            target = target.replace("'", "").strip().toUpperCase(Locale.ROOT);
        }
        if (target.isEmpty()) {
            return;
        }
        // CALL names the program itself; LINK and TRANSFER take a literal or a field.
        boolean literal = words.get(0).equals("CALL") || quoted;
        calls.add(new EasytrieveProgram.Call(words.get(0), target, literal,
                new SourcePosition(raw.file(), raw.line(), 1,
                        SourcePosition.UNKNOWN_BYTE_OFFSET)));
    }

    private void readSql(StatementReader.Raw raw) {
        String text = raw.text().strip();
        String body = text.length() > 3 ? text.substring(3).strip() : "";
        if (body.isEmpty()) {
            return;
        }
        if (body.regionMatches(true, 0, "INCLUDE", 0, 7)) {
            // The fields come from the Db2 catalogue: the table is named, its columns are not.
            catalogFields = true;
            Matcher from = Pattern.compile("(?i)\\bFROM\\s+([^\\s)]+)").matcher(body);
            if (from.find() && currentFile != null) {
                currentFile.tables.add(from.group(1).toUpperCase(Locale.ROOT));
            }
            return;
        }
        sql.add(new EasytrieveProgram.SqlBlock(body, rangeOf(raw)));
    }

    private EasytrieveStatement statement(StatementReader.Raw raw, int at) {
        return new EasytrieveStatement(raw.words().get(0), raw.words(), raw.file(),
                raw.line(), raw.endLine(), at);
    }

    private void expandMacro(StatementReader.Raw raw) {
        String macroName = raw.words().get(0).substring(1);
        SourcePosition at = new SourcePosition(raw.file(), raw.line(), 1,
                SourcePosition.UNKNOWN_BYTE_OFFSET);
        List<SourceLine> body = instreamMacros.get(macroName);
        if (body == null) {
            body = macros.resolve(macroName).orElse(null);
        }
        if (body == null || expanding.contains(macroName)
                || expanding.size() >= MAX_MACRO_DEPTH) {
            macroUses.add(new EasytrieveProgram.MacroUse(macroName, false, at));
            return;
        }
        macroUses.add(new EasytrieveProgram.MacroUse(macroName, true, at));
        expanding.push(macroName);
        readers.push(new StatementReader(substituted(body, raw.words())));
    }

}
