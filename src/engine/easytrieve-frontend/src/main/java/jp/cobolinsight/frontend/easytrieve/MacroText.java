package jp.cobolinsight.frontend.easytrieve;

import jp.cobolinsight.frontend.easytrieve.EasytrieveSourceParser.SourceLine;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static jp.cobolinsight.frontend.easytrieve.EasytrieveSourceParser.MACRO_HEAD;
import static jp.cobolinsight.frontend.easytrieve.ProgramBuilder.NUMBER;
import static jp.cobolinsight.frontend.easytrieve.StatementWords.matchingParenthesis;

/** The text of a macro invocation: its arguments, and the macro body with them substituted. */
final class MacroText {

    private MacroText() {
    }

    /**
     * The macro body with the invocation's values put in for its parameters. The prototype is
     * {@code MACRO [n] name… [keyword default]…}: the first {@code n} names are positional and
     * the rest come in pairs of a keyword and its default; with no count every name is
     * positional. The prototype line itself is left out of the result.
     */
    static List<SourceLine> substituted(List<SourceLine> body, List<String> invocation) {
        int head = -1;
        for (int i = 0; i < body.size(); i++) {
            String line = body.get(i).text().strip();
            if (line.isEmpty() || line.charAt(0) == '*') {
                continue;
            }
            if (MACRO_HEAD.matcher(line).find()) {
                head = i;
            }
            break;
        }
        if (head < 0) {
            return body;
        }
        StatementReader.Raw prototype =
                new StatementReader(List.of(body.get(head))).next();
        List<String> names = prototype == null ? List.of()
                : prototype.words().subList(1, prototype.words().size());
        int positional = names.size();
        if (!names.isEmpty() && NUMBER.matcher(names.get(0)).matches()) {
            positional = Math.min(Integer.parseInt(names.get(0)), names.size() - 1);
            names = names.subList(1, names.size());
        }
        Map<String, String> values = new LinkedHashMap<>();
        for (int i = 0; i < positional && i < names.size(); i++) {
            values.put(names.get(i), "");
        }
        for (int i = positional; i + 1 < names.size(); i += 2) {
            values.put(names.get(i), names.get(i + 1));
        }
        List<String> arguments = groupedArguments(invocation.subList(1, invocation.size()));
        int position = 0;
        for (int i = 0; i < arguments.size(); i++) {
            String argument = arguments.get(i);
            boolean keyword = values.containsKey(argument) && i + 1 < arguments.size()
                    && names.indexOf(argument) >= positional;
            if (keyword) {
                values.put(argument, arguments.get(++i));
            } else if (position < positional) {
                values.put(names.get(position++), argument);
            }
        }
        List<String> longestFirst = new ArrayList<>(values.keySet());
        longestFirst.sort(Comparator.comparingInt(String::length).reversed());
        List<SourceLine> out = new ArrayList<>();
        for (int i = head + 1; i < body.size(); i++) {
            SourceLine line = body.get(i);
            String text = line.text();
            if (text.indexOf('&') >= 0) {
                for (String parameter : longestFirst) {
                    String value = Matcher.quoteReplacement(values.get(parameter));
                    text = text.replaceAll("(?i)&" + Pattern.quote(parameter) + "\\.?", value);
                }
            }
            out.add(new SourceLine(text, line.file(), line.line()));
        }
        return out;
    }

    /** The words of an invocation with each parenthesised group made one value, parentheses off. */
    private static List<String> groupedArguments(List<String> words) {
        List<String> arguments = new ArrayList<>();
        for (int i = 0; i < words.size(); i++) {
            if (!words.get(i).equals("(")) {
                arguments.add(words.get(i));
                continue;
            }
            int close = matchingParenthesis(words, i);
            arguments.add(String.join(" ", words.subList(i + 1, close)));
            i = close;
        }
        return arguments;
    }
}
