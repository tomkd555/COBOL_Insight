package jp.cobolinsight.frontend.jcl;

import jp.cobolinsight.frontend.jcl.JclStatements.Kind;
import jp.cobolinsight.frontend.jcl.JclStatements.Statement;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static jp.cobolinsight.frontend.jcl.JclStatements.statement;
import static jp.cobolinsight.frontend.jcl.JclStatements.strip;

/** Reads the in-stream data after a DD * or DD DATA statement up to its delimiter. */
final class InStreamReader {

    private InStreamReader() {
    }

    /** DLM= wherever it stands in an operand, whatever case it was written in. */
    static final Pattern DLM = Pattern.compile("DLM=", Pattern.CASE_INSENSITIVE);

    /** The in-stream data of a {@code DD *}, a {@code DD DATA} or an XMIT payload. */
    static int readInStreamData(String[] lines, int from, List<Statement> statements,
            Kind kind, String operand) {
        String folded = operand.toUpperCase(Locale.ROOT);
        // DATA exactly. An operand that merely starts with those four letters is an ordinary
        // keyword parameter such as DATACLAS=, and the lines under it are statements of their own.
        boolean data = kind == Kind.XMIT || folded.equals("DATA")
                || folded.startsWith("DATA,") || folded.startsWith("DATA ");
        if (!data && !folded.startsWith("*")) {
            return from;
        }
        String delimiter = delimiterOf(operand);
        // A DLM= names the one thing that ends the stream, whether the DD writes DATA or an
        // asterisk: with it named, the next JCL statement no longer closes the stream either.
        boolean named = DLM.matcher(operand).find();
        int end = from;
        while (end < lines.length) {
            String body = strip(lines[end]);
            if (body.startsWith(delimiter)) {
                break;
            }
            // A DD * stream also ends where the next JCL statement begins; DD DATA does not, which
            // is what lets a job's own JCL be written as data.
            if (!data && delimiter.equals("/*") && body.startsWith("//")) {
                break;
            }
            end++;
        }
        boolean unterminated = end >= lines.length;
        if (unterminated) {
            // Nothing closed the stream, so it stops at the last line that carries text rather
            // than at the empty line a trailing newline leaves behind.
            while (end > from && strip(lines[end - 1]).isBlank()) {
                end--;
            }
        }
        if (end > from) {
            statements.add(statement(Kind.DATA, "", "", "", lines, from, end - 1));
            // A DD * stream with no DLM= ends at the next statement as well, so the end of the
            // file closes it. Only a stream its delimiter alone can end is left open, and the
            // statement that opened it carries the delimiter so the parser can name it.
            if (unterminated && (data || named)) {
                int at = statements.size() - 2;
                Statement opener = statements.get(at);
                statements.set(at, new Statement(opener.kind(), opener.name(),
                        opener.concatenatedTo(), delimiter, opener.line(), opener.endLine(),
                        opener.text()));
            }
        }
        return end;
    }

    /** The delimiter that ends the stream: the DLM= value when one is named, else {@code /*}. */
    private static String delimiterOf(String operand) {
        Matcher matcher = DLM.matcher(operand);
        if (!matcher.find()) {
            return "/*";
        }
        String value = operand.substring(matcher.end());
        if (value.startsWith("'")) {
            int close = value.indexOf('\'', 1);
            return close > 1 ? value.substring(1, close) : "/*";
        }
        int end = 0;
        while (end < value.length() && value.charAt(end) != ',') {
            end++;
        }
        return end == 0 ? "/*" : value.substring(0, end);
    }
}
