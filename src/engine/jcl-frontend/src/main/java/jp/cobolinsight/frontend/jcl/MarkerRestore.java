package jp.cobolinsight.frontend.jcl;

import jp.cobolinsight.core.jcl.JclDdStatement;
import jp.cobolinsight.core.jcl.JclMemberMiss;
import jp.cobolinsight.core.jcl.JclOverrideMiss;
import jp.cobolinsight.core.jcl.JclReferbackMiss;
import jp.cobolinsight.core.jcl.JclStep;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static jp.cobolinsight.frontend.jcl.MapaJclParser.PARM;

/** Puts the scheduler tokens the markers stood in for back into the finished model. */
final class MarkerRestore {

    private MarkerRestore() {
    }

    /**
     * Puts the scheduler tokens back into every string of the finished steps. The fields a DD
     * reads out of its parameters are built again from the restored map, so the data set name a
     * reader sees and the parameter it came from say the same thing.
     */
    static List<JclStep> restore(SchedulerMarkers markers, List<JclStep> steps) {
        if (markers.isEmpty()) {
            return steps;
        }
        List<JclStep> out = new ArrayList<>();
        for (JclStep step : steps) {
            Map<String, String> parameters = restoreValues(markers, step.parameters());
            out.add(new JclStep(markers.restore(step.name()), step.execKind(),
                    markers.restore(step.target()), step.condition().map(markers::restore),
                    restoreDds(markers, step.ddStatements()), parameters,
                    Optional.ofNullable(parameters.get(PARM)).map(JclParameters::unquote),
                    step.procStepName().map(markers::restore), step.utility(), step.position()));
        }
        return out;
    }

    static List<JclDdStatement> restoreDds(SchedulerMarkers markers,
            List<JclDdStatement> dds) {
        if (markers.isEmpty()) {
            return dds;
        }
        List<JclDdStatement> out = new ArrayList<>();
        for (JclDdStatement dd : dds) {
            out.add(StepRewrites.ddStatement(markers.restore(dd.ddName()),
                    restoreValues(markers, dd.parameters()), dd.inStreamData(), dd.concatIndex(),
                    dd.position()));
        }
        return out;
    }

    static Map<String, String> restoreValues(SchedulerMarkers markers,
            Map<String, String> parameters) {
        if (markers.isEmpty() || parameters.isEmpty()) {
            return parameters;
        }
        Map<String, String> out = new LinkedHashMap<>();
        parameters.forEach((keyword, value) -> out.put(keyword, markers.restore(value)));
        return out;
    }

    /**
     * The overrides nothing could be done with, quoting the author's own text. The name an override
     * is reported by is the name the statement writes, so a scheduler token in it belongs to the
     * reader the same way it does in a diagnostic.
     */
    static List<JclOverrideMiss> restoreOverrides(SchedulerMarkers markers,
            List<JclOverrideMiss> misses) {
        if (markers.isEmpty()) {
            return misses;
        }
        return misses.stream()
                .map(miss -> new JclOverrideMiss(miss.line(), markers.restore(miss.text())))
                .toList();
    }

    /** The members the library does not hold, named the way the statement names them. */
    static List<JclMemberMiss> restoreMembers(SchedulerMarkers markers,
            List<JclMemberMiss> misses) {
        if (markers.isEmpty()) {
            return misses;
        }
        return misses.stream().map(miss -> new JclMemberMiss(miss.line(), miss.kind(),
                markers.restore(miss.name()))).toList();
    }

    /** The referbacks nothing could be resolved against, quoting the author's own text. */
    static List<JclReferbackMiss> restoreReferbacks(SchedulerMarkers markers,
            List<JclReferbackMiss> misses) {
        if (markers.isEmpty()) {
            return misses;
        }
        return misses.stream()
                .map(miss -> new JclReferbackMiss(miss.line(), markers.restore(miss.text())))
                .toList();
    }

    static Map<String, Map<String, String>> restoreOutputStatements(
            SchedulerMarkers markers, Map<String, Map<String, String>> statements) {
        if (markers.isEmpty() || statements.isEmpty()) {
            return statements;
        }
        Map<String, Map<String, String>> out = new LinkedHashMap<>();
        statements.forEach((name, parameters) ->
                out.put(markers.restore(name), restoreValues(markers, parameters)));
        return out;
    }
}
