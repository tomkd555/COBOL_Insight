package jp.cobolinsight.app.pipeline;

import jp.cobolinsight.core.jcl.JclDataset;
import jp.cobolinsight.core.jcl.JclDdStatement;
import jp.cobolinsight.core.jcl.JclDisposition;
import jp.cobolinsight.core.jcl.JclStep;
import jp.cobolinsight.core.jcl.JclUtilityFacts;
import jp.cobolinsight.core.json.JsonWriter;
import jp.cobolinsight.core.sql.SqlDeclaredColumn;
import jp.cobolinsight.core.sql.SqlSetPair;
import jp.cobolinsight.core.sql.SqlStatementModel;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** The JSON detail columns of the SQL, JCL and call graph rows. */
final class DetailJson {

    private DetailJson() {
    }

    /** Everything the SQL frontend read off one statement that its own columns do not carry. */
    static String sqlDetailJson(SqlStatementModel statement) {
        JsonWriter writer = new JsonWriter().beginObject();
        statement.diagnostic().ifPresent(text -> writer.name("diagnostic").value(text));
        statement.positionedCursor()
                .ifPresent(cursor -> writer.name("positionedCursor").value(cursor));
        writeStrings(writer, "referencedTables", statement.referencedTables());
        statement.declaredTable().ifPresent(table -> writer.name("declaredTable").value(table));
        writeStrings(writer, "intoTargets", statement.intoTargets());
        writeStrings(writer, "selectList", statement.selectList());
        writeStrings(writer, "insertColumns", statement.insertColumns());
        writeStrings(writer, "insertValues", statement.insertValues());
        writeStrings(writer, "forUpdateColumns", statement.forUpdateColumns());
        writer.name("hostVariables").beginArray();
        statement.hostVariables().forEach(binding -> {
            writer.beginObject().name("name").value(binding.originalName());
            binding.indicatorName().ifPresent(name -> writer.name("indicator").value(name));
            writer.endObject();
        });
        writer.endArray().name("setPairs").beginArray();
        for (SqlSetPair pair : statement.setPairs()) {
            writer.beginObject().name("column").value(pair.column())
                    .name("value").value(pair.value()).endObject();
        }
        writer.endArray().name("declaredColumns").beginArray();
        for (SqlDeclaredColumn column : statement.declaredColumns()) {
            writer.beginObject().name("name").value(column.name())
                    .name("type").value(column.type())
                    .name("nullable").value(column.nullable()).endObject();
        }
        writer.endArray();
        statement.whenever().ifPresent(clause -> {
            writer.name("whenever").beginObject().name("condition").value(clause.condition());
            clause.target().ifPresent(target -> writer.name("target").value(target));
            writer.endObject();
        });
        statement.includeMember().ifPresent(member -> writer.name("includeMember").value(member));
        statement.procedureName()
                .ifPresent(procedure -> writer.name("procedureName").value(procedure));
        statement.statementName().ifPresent(name -> writer.name("statementName").value(name));
        statement.isolation().ifPresent(isolation -> writer.name("isolation").value(isolation));
        statement.rowsetSize().ifPresent(size -> writer.name("rowsetSize").value(size));
        statement.rowsetHostVariable()
                .ifPresent(name -> writer.name("rowsetHostVariable").value(name));
        writer.name("withHold").value(statement.withHold());
        writer.name("forUpdate").value(statement.forUpdate());
        writer.name("hasWhere").value(statement.hasWhere());
        writer.name("hasOrderBy").value(statement.hasOrderBy());
        writer.name("dynamic").value(statement.dynamic());
        return writer.endObject().toString();
    }

    private static void writeStrings(JsonWriter writer, String name, List<String> values) {
        writer.name(name).beginArray();
        values.forEach(writer::value);
        writer.endArray();
    }

    /** The data set a DD names, member and relative generation written the way the DSN spells them. */
    static String datasetTextOf(JclDdStatement dd) {
        if (dd.dataset().isEmpty()) {
            return dd.datasetName().orElse(null);
        }
        JclDataset dataset = dd.dataset().orElseThrow();
        if (dataset.member().isPresent()) {
            return dataset.name() + "(" + dataset.member().orElseThrow() + ")";
        }
        return dataset.gdgRelative()
                .map(generation -> dataset.name() + "("
                        + (generation > 0 ? "+" + generation : String.valueOf(generation)) + ")")
                .orElseGet(dataset::name);
    }

    /** A step's EXEC parameters, its PARM, its COND and what its control cards said. */
    static String stepDetailJson(JclStep step) {
        JsonWriter writer = new JsonWriter().beginObject();
        writeStringMap(writer, "parameters", step.parameters());
        step.parm().ifPresent(parm -> writer.name("parm").value(parm));
        step.condition().ifPresent(condition -> writer.name("condition").value(condition));
        step.utility().ifPresent(facts -> writeUtilityFacts(writer, facts));
        return writer.endObject().toString();
    }

    private static void writeUtilityFacts(JsonWriter writer, JclUtilityFacts facts) {
        writer.name("utility").beginObject();
        writer.name("programRuns").beginArray();
        for (JclUtilityFacts.ProgramRun run : facts.programRuns()) {
            writer.beginObject().name("program").value(run.program());
            run.plan().ifPresent(plan -> writer.name("plan").value(plan));
            run.parms().ifPresent(parms -> writer.name("parms").value(parms));
            run.library().ifPresent(library -> writer.name("library").value(library));
            if (!run.environment().isEmpty()) {
                writer.name("environment").value(run.environment());
            }
            run.psb().ifPresent(psb -> writer.name("psb").value(psb));
            writer.endObject();
        }
        writer.endArray().name("binds").beginArray();
        for (JclUtilityFacts.BindRequest bind : facts.binds()) {
            writer.beginObject().name("kind").value(bind.kind()).name("name").value(bind.name())
                    .name("members").beginArray();
            bind.members().forEach(writer::value);
            writer.endArray();
            writeStringMap(writer, "options", bind.options());
            writer.endObject();
        }
        writer.endArray().name("datasetUses").beginArray();
        for (JclUtilityFacts.DatasetUse use : facts.datasetUses()) {
            writer.beginObject().name("dataset").value(use.dataset())
                    .name("access").value(use.access().name()).endObject();
        }
        writer.endArray().name("tableUses").beginArray();
        for (JclUtilityFacts.TableUse use : facts.tableUses()) {
            writer.beginObject().name("table").value(use.table())
                    .name("access").value(use.access().name()).endObject();
        }
        writer.endArray().name("ddRoles").beginObject();
        facts.ddRoles().forEach((ddName, access) -> writer.name(ddName).value(access.name()));
        writer.endObject();
        if (!facts.resourceDefinitions().isEmpty()) {
            writer.name("resourceDefinitions").beginArray();
            for (JclUtilityFacts.ResourceDefinition definition : facts.resourceDefinitions()) {
                writer.beginObject().name("type").value(definition.type())
                        .name("name").value(definition.name());
                writeStringMap(writer, "attributes", definition.attributes());
                writer.endObject();
            }
            writer.endArray();
        }
        writer.endObject();
    }

    /** A DD's parameters, the DSN and DISP read apart, and how many in-stream lines it carries. */
    static String ddDetailJson(JclDdStatement dd) {
        JsonWriter writer = new JsonWriter().beginObject();
        writeStringMap(writer, "parameters", dd.parameters());
        dd.dataset().ifPresent(dataset -> {
            writer.name("dataset").beginObject().name("name").value(dataset.name());
            dataset.member().ifPresent(member -> writer.name("member").value(member));
            dataset.gdgRelative()
                    .ifPresent(generation -> writer.name("gdgRelative").value(generation));
            if (dataset.temporary()) {
                writer.name("temporary").value(true);
            }
            dataset.referback().ifPresent(text -> writer.name("referback").value(text));
            writer.endObject();
        });
        dd.disposition().ifPresent(disposition -> writeDisposition(writer, disposition));
        dd.sysout().ifPresent(sysout -> writer.name("sysout").value(sysout));
        if (dd.dummy()) {
            writer.name("dummy").value(true);
        }
        writeStringMap(writer, "referbacks", dd.referbacks());
        writer.name("inStreamLines").value(dd.inStreamData().size());
        writer.name("concatIndex").value(dd.concatIndex());
        return writer.endObject().toString();
    }

    private static void writeDisposition(JsonWriter writer, JclDisposition disposition) {
        writer.name("disposition").beginObject().name("status").value(disposition.status());
        disposition.normal().ifPresent(normal -> writer.name("normal").value(normal));
        disposition.abnormal().ifPresent(abnormal -> writer.name("abnormal").value(abnormal));
        writer.name("raw").value(disposition.raw()).endObject();
    }

    private static void writeStringMap(JsonWriter writer, String name, Map<String, String> map) {
        writer.name(name).beginObject();
        map.forEach((key, value) -> writer.name(key).value(value));
        writer.endObject();
    }

    /**
     * The attributes an edge carries beyond {@code access}, as a JSON object, or null where it
     * carries none. {@code access} has a column of its own, so repeating it here would be two
     * places to keep in step for nothing.
     */
    static String attributesJson(Map<String, String> attributes) {
        Map<String, String> rest = new TreeMap<>(attributes);
        rest.remove("access");
        if (rest.isEmpty()) {
            return null;
        }
        JsonWriter writer = new JsonWriter().beginObject();
        rest.forEach((key, value) -> writer.name(key).value(value));
        return writer.endObject().toString();
    }
}
