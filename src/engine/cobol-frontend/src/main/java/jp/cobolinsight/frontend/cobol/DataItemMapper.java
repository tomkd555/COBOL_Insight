package jp.cobolinsight.frontend.cobol;

import jp.cobolinsight.core.semantic.ConditionName;
import jp.cobolinsight.core.semantic.DataItem;
import jp.cobolinsight.core.semantic.Occurs;
import org.eclipse.lsp.cobol.common.model.tree.Node;
import org.eclipse.lsp.cobol.common.model.tree.variable.ElementaryItemNode;
import org.eclipse.lsp.cobol.common.model.tree.variable.ElementaryNode;
import org.eclipse.lsp.cobol.common.model.tree.variable.MultiTableDataNameNode;
import org.eclipse.lsp.cobol.common.model.tree.variable.OccursClause;
import org.eclipse.lsp.cobol.common.model.tree.variable.StandAloneDataItemNode;
import org.eclipse.lsp.cobol.common.model.tree.variable.TableDataNameNode;
import org.eclipse.lsp.cobol.common.model.tree.variable.UsageFormat;
import org.eclipse.lsp.cobol.common.model.tree.variable.VariableUsageNode;
import org.eclipse.lsp.cobol.common.model.tree.variable.VariableWithLevelNode;
import org.eclipse.lsp.cobol.common.model.tree.variables.ConditionDataNameNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static jp.cobolinsight.frontend.cobol.SourceLocations.isImplicit;

/** Maps the data description entries of the DATA DIVISION to data items. */
final class DataItemMapper {

    private final SourceLocations locations;

    DataItemMapper(SourceLocations locations) {
        this.locations = locations;
    }

    void collectDataItems(Node parent, List<DataItem> out) {
        for (Node child : parent.getChildren()) {
            if (isImplicit(child)) {
                continue;
            }
            if (child instanceof VariableWithLevelNode variable
                    && !(child instanceof ConditionDataNameNode)
                    && isMappableLevel(variable.getLevel())) {
                out.add(mapDataItem(variable));
            } else {
                collectDataItems(child, out);
            }
        }
    }

    private DataItem mapDataItem(VariableWithLevelNode variable) {
        Optional<String> picture = Optional.empty();
        Optional<String> usage = Optional.empty();
        if (variable instanceof ElementaryNode elementary) {
            picture = Optional.ofNullable(elementary.getPicClause()).map(String::trim)
                    .filter(p -> !p.isEmpty());
            usage = usageOf(elementary.getUsageFormat());
        }
        Optional<String> value = valueOf(variable);
        Optional<Occurs> occurs = occursOf(variable);
        Optional<String> redefines = Optional.empty();
        if (variable.isRedefines()) {
            redefines = variable.getChildren().stream()
                    .filter(VariableUsageNode.class::isInstance)
                    .map(n -> ((VariableUsageNode) n).getName())
                    .findFirst();
        }
        List<ConditionName> conditionNames = new ArrayList<>();
        List<DataItem> children = new ArrayList<>();
        for (Node child : variable.getChildren()) {
            if (isImplicit(child)) {
                continue;
            }
            if (child instanceof ConditionDataNameNode condition) {
                mapConditionName(condition).ifPresent(conditionNames::add);
            } else if (child instanceof VariableWithLevelNode nested
                    && isMappableLevel(nested.getLevel())) {
                children.add(mapDataItem(nested));
            }
        }
        return new DataItem(variable.getLevel(), variable.getName(), picture, usage, value,
                redefines, occurs, conditionNames, children, locations.positionOf(variable.getLocality()));
    }

    /**
     * Level numbers that count as data items: hierarchical items 01-49, 66 (RENAMES), and
     * 77 (standalone items). An 88 condition name has no storage of its own and is kept as its
     * parent item's conditionNames rather than as a data item.
     */
    private static boolean isMappableLevel(int level) {
        return (level >= 1 && level <= 49) || level == 66 || level == 77;
    }

    /** Retrieves the VALUE clause. Absence of VALUE comes back as an empty string, so it is treated as empty/absent. */
    private static Optional<String> valueOf(VariableWithLevelNode variable) {
        String value = null;
        if (variable instanceof ElementaryItemNode elementary) {
            value = elementary.getValue();
        } else if (variable instanceof TableDataNameNode table) {
            value = table.getValue();
        } else if (variable instanceof StandAloneDataItemNode standAlone) {
            value = standAlone.getValue();
        }
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(value.trim());
    }

    private static Optional<String> usageOf(UsageFormat usageFormat) {
        if (usageFormat == null || usageFormat == UsageFormat.UNDEFINED) {
            return Optional.empty();
        }
        return Optional.of(usageFormat.name().replace('_', '-'));
    }

    private static Optional<Occurs> occursOf(VariableWithLevelNode variable) {
        if (variable instanceof TableDataNameNode table) {
            int times = table.getOccursTimes();
            return Optional.of(new Occurs(times, times, Optional.empty()));
        }
        if (variable instanceof MultiTableDataNameNode multi) {
            OccursClause clause = multi.getOccursClause();
            if (clause != null && clause.getFrom() != null) {
                int from = clause.getFrom();
                int to = clause.getTo() != null ? clause.getTo() : from;
                return Optional.of(new Occurs(Math.min(from, to), Math.max(from, to),
                        Optional.empty()));
            }
        }
        return Optional.empty();
    }

    private Optional<ConditionName> mapConditionName(ConditionDataNameNode condition) {
        List<String> values = condition.getValueIntervals().stream()
                .map(interval -> interval.getTo() == null ? interval.getFrom()
                        : interval.getFrom() + " THRU " + interval.getTo())
                .toList();
        if (values.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new ConditionName(condition.getName(), values,
                locations.positionOf(condition.getLocality())));
    }
}
