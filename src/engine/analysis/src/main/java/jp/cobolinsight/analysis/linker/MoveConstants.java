package jp.cobolinsight.analysis.linker;

import jp.cobolinsight.core.semantic.CobolSemanticModel;
import jp.cobolinsight.core.semantic.CompoundStatement;
import jp.cobolinsight.core.semantic.DataItem;
import jp.cobolinsight.core.semantic.Procedure;
import jp.cobolinsight.core.semantic.SimpleStatement;
import jp.cobolinsight.core.semantic.Statement;
import jp.cobolinsight.core.semantic.StatementBlock;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The constant values a program's MOVE statements and VALUE clauses give its data items. */
final class MoveConstants {

    private MoveConstants() {
    }

    private static final Pattern MOVE_LITERAL = Pattern.compile(
            "^MOVE\\s+(?:'([^']*)'|\"([^\"]*)\")\\s+TO\\s+(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    static final Pattern QUOTED_LITERAL = Pattern.compile("^(?:'([^']*)'|\"([^\"]*)\")$");

    /**
     * Resolves an EXEC CICS operand value into the set of names to draw an edge to. If the
     * value is a data item name in the program, it is a variable reference and is resolved by
     * MOVE constant propagation. A variable whose constant cannot be identified returns an
     * empty set; a value that is not a data name is a literal and is returned as-is.
     */
    static Set<String> resolveCicsOperand(String operand, Set<String> dataNames,
            Map<String, Set<String>> constantsByVariable) {
        String upper = operand.toUpperCase(Locale.ROOT);
        if (!dataNames.contains(upper)) {
            return Set.of(operand);
        }
        return constantsByVariable.getOrDefault(upper, Set.of());
    }

    static Set<String> dataItemNames(CobolSemanticModel model) {
        Set<String> names = new TreeSet<>();
        for (DataItem item : model.dataItems()) {
            names.add(item.name().toUpperCase(Locale.ROOT));
        }
        return names;
    }

    /**
     * Collects "variable name (uppercased) -> the set of constant literals it is set to" from
     * every MOVE statement in the program and from the VALUE clause of every data item. A
     * program name held in a VALUE and never reassigned is the common field idiom for a
     * dynamic CALL.
     */
    static Map<String, Set<String>> collectMoveConstants(CobolSemanticModel model) {
        Map<String, Set<String>> constants = new TreeMap<>();
        collectValueConstants(model.dataItems(), constants);
        for (Procedure procedure : model.procedures()) {
            collectMoveConstants(procedure.statements(), constants);
        }
        return constants;
    }

    private static void collectValueConstants(List<DataItem> items,
            Map<String, Set<String>> constants) {
        for (DataItem item : items) {
            item.value().ifPresent(value -> {
                Matcher matcher = QUOTED_LITERAL.matcher(value.trim());
                if (matcher.matches()) {
                    constants.computeIfAbsent(item.name().toUpperCase(Locale.ROOT),
                            k -> new TreeSet<>()).add(
                                    matcher.group(1) != null ? matcher.group(1) : matcher.group(2));
                }
            });
            collectValueConstants(item.children(), constants);
        }
    }

    static void collectMoveConstants(List<Statement> statements,
            Map<String, Set<String>> constants) {
        for (Statement statement : statements) {
            if (statement instanceof CompoundStatement compound) {
                for (StatementBlock block : compound.blocks()) {
                    collectMoveConstants(block.statements(), constants);
                }
                continue;
            }
            if (!(statement instanceof SimpleStatement simple)
                    || !"MOVE".equalsIgnoreCase(simple.verb())) {
                continue;
            }
            Matcher matcher = MOVE_LITERAL.matcher(simple.text().trim());
            if (!matcher.matches()) {
                continue;
            }
            String literal = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
            String[] tokens = matcher.group(3).trim().split("[,\\s]+");
            for (int i = 0; i < tokens.length; i++) {
                String name = stripTrailingPeriod(tokens[i]);
                // A qualified name (A OF B, A IN B) is registered under its leading data name, and the qualifier part is skipped over
                while (i + 2 < tokens.length && isQualifierKeyword(tokens[i + 1])) {
                    i += 2;
                }
                if (!name.isBlank()) {
                    constants.computeIfAbsent(name.toUpperCase(Locale.ROOT),
                            k -> new TreeSet<>()).add(literal);
                }
            }
        }
    }

    private static boolean isQualifierKeyword(String token) {
        String name = stripTrailingPeriod(token);
        return "OF".equalsIgnoreCase(name) || "IN".equalsIgnoreCase(name);
    }

    private static String stripTrailingPeriod(String token) {
        return token.endsWith(".") ? token.substring(0, token.length() - 1) : token;
    }
}
