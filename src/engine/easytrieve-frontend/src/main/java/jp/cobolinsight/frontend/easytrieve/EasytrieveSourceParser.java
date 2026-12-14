package jp.cobolinsight.frontend.easytrieve;

import jp.cobolinsight.core.easytrieve.EasytrieveProgram;
import jp.cobolinsight.core.source.DecodedSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Reads an Easytrieve Plus program into {@link EasytrieveProgram}.
 *
 * <p>The language has three parts, in this order: the environment (PARM), the library (FILE
 * statements and the field definitions under them, working storage) and the activities (JOB, SORT,
 * PROGRAM, SCREEN), each with its statements, then its procedures, then its reports. The reader
 * follows that order and nothing else: it does not check that a statement is one the compiler
 * would accept, so a program the compiler rejects still yields a model of what it declares.
 *
 * <p>A macro invocation ({@code %NAME}) is expanded in place from the member a
 * {@link MacroResolver} finds, or from an in-stream macro the program defines between MSTART and
 * MEND, with the parameters substituted the way the macro's own prototype names them. An invocation
 * whose member is not found is recorded and read past.
 */
public final class EasytrieveSourceParser {

    /** One physical line of source and where it stands. */
    public record SourceLine(String text, String file, int line) {
    }

    /** Finds the lines of the macro member a {@code %NAME} invocation names. */
    @FunctionalInterface
    public interface MacroResolver {

        MacroResolver NONE = name -> Optional.empty();

        Optional<List<SourceLine>> resolve(String name);
    }

    static final Pattern MACRO_HEAD = Pattern.compile("(?i)^MACRO(\\s|$)");

    /** The lines of a decoded source, numbered from 1 in the file they stand in. */
    public static List<SourceLine> linesOf(String text, String file) {
        List<SourceLine> lines = new ArrayList<>();
        int number = 1;
        for (String line : text.split("\\r\\n|\\r|\\n|\\u0085", -1)) {
            lines.add(new SourceLine(line, file, number++));
        }
        return lines;
    }

    /**
     * Whether the text is a macro member rather than a program: its first statement is the MACRO
     * prototype. A macro is read through the programs that invoke it.
     */
    public static boolean isMacroMember(String text) {
        for (String line : text.split("\\r\\n|\\r|\\n|\\u0085", -1)) {
            String body = line.strip();
            if (body.isEmpty() || body.charAt(0) == '*') {
                continue;
            }
            return MACRO_HEAD.matcher(body).find();
        }
        return false;
    }

    /** A program that stands in a member of its own, named after the member. */
    public EasytrieveProgram parse(DecodedSource source, MacroResolver macros) {
        return parse(memberNameOf(source.path()), source.path(),
                linesOf(source.text(), source.path()), Optional.empty(), macros);
    }

    /** A program given as lines: the in-stream source of a JCL step, or a member already split. */
    public EasytrieveProgram parse(String name, String sourceFile, List<SourceLine> lines,
            Optional<EasytrieveProgram.Host> host, MacroResolver macros) {
        return new ProgramBuilder(name, sourceFile, host, macros).build(lines);
    }

    /** The member name a path stands for: the file name without its extension, upper case. */
    public static String memberNameOf(String path) {
        String file = path.substring(Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1);
        int dot = file.lastIndexOf('.');
        return (dot <= 0 ? file : file.substring(0, dot)).toUpperCase(Locale.ROOT);
    }

}
