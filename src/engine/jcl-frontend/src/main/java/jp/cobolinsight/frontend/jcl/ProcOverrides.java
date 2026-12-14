package jp.cobolinsight.frontend.jcl;

import jp.cobolinsight.core.jcl.JclDdStatement;
import jp.cobolinsight.core.jcl.JclOverrideMiss;
import jp.cobolinsight.core.jcl.JclStep;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static jp.cobolinsight.frontend.jcl.MapaJclParser.OVERRIDABLE_KEYWORDS;
import static jp.cobolinsight.frontend.jcl.MapaJclParser.PARM;
import static jp.cobolinsight.frontend.jcl.StepRewrites.position;
import static jp.cobolinsight.frontend.jcl.StepRewrites.unqualifiedTarget;
import static jp.cobolinsight.frontend.jcl.StepRewrites.withDds;
import static jp.cobolinsight.frontend.jcl.StepRewrites.withParameter;
import static jp.cobolinsight.frontend.jcl.StepRewrites.withoutParm;

/** Applies the overrides a PROC call writes to the steps of the PROC, and records those that name nothing. */
final class ProcOverrides {

    private final List<JclOverrideMiss> unresolvedOverrides;

    ProcOverrides(List<JclOverrideMiss> unresolvedOverrides) {
        this.unresolvedOverrides = unresolvedOverrides;
    }

    /**
     * Every override of a PROC call nothing expanded. The rows stay where the author wrote
     * them, on the call step, so the model still says what the job asked for; each of them is
     * recorded as a miss because no step of a PROC took it.
     */
    void unplaced(List<JclDdStatement> overrides, Map<String, String> parameters,
            int line) {
        for (JclDdStatement override : overrides) {
            if (override.ddName().indexOf('.') >= 0) {
                unresolvedOverrides.add(
                        new JclOverrideMiss(override.position().line(), override.ddName()));
            }
        }
        for (String keyword : parameters.keySet()) {
            if (keyword.indexOf('.') >= 0) {
                unresolvedOverrides.add(new JclOverrideMiss(line, keyword));
            }
        }
    }

    /**
     * The PROC's steps with the call's overrides written into them.
     *
     * <p>A DD override qualified {@code procstep.} names the step it belongs to; an unqualified
     * one names the PROC's first step, and where that step is itself a PROC call the override
     * carries on down into what that call expanded to. The override's keywords replace or add
     * to the DD's own, so a DSN override on its own leaves the DISP the PROC coded. A DD the
     * PROC does not carry is an addition; a concatenation of overrides is matched against the
     * concatenation of the DD it names entry by entry.
     *
     * <p>An EXEC keyword qualified {@code .procstep} replaces that step's parameter. An
     * unqualified one follows the JCL Reference: PARM reaches the PROC's first step and
     * nullifies the PARM of every other, while every other keyword reaches every step of the
     * PROC. An override naming a step that is not there is recorded as a miss; a DD override
     * among them stays on the call step, where the author wrote it, so the model still says
     * what the job asked for.
     */
    Applied applyOverrides(List<JclStep> body, String callName,
            List<JclDdStatement> overrides, Map<String, String> parameters, int line) {
        List<JclStep> steps = new ArrayList<>(body);
        // Only the PROC's own steps may be overridden: a step of a PROC it calls in turn is
        // one level too far down, which is what the extra dot in its name says.
        Map<String, Integer> directAt = new LinkedHashMap<>();
        for (int at = 0; at < steps.size(); at++) {
            String stepName = steps.get(at).name();
            if (stepName.startsWith(callName + ".")
                    && stepName.indexOf('.', callName.length() + 1) < 0) {
                directAt.put(stepName.substring(callName.length() + 1), at);
            }
        }
        List<Integer> direct = List.copyOf(directAt.values());
        parameters.forEach((keyword, value) -> {
            int dot = keyword.indexOf('.');
            if (dot >= 0) {
                Integer at = directAt.get(keyword.substring(dot + 1));
                if (at == null) {
                    unresolvedOverrides.add(new JclOverrideMiss(line, keyword));
                    return;
                }
                steps.set(at, withParameter(steps.get(at), keyword.substring(0, dot), value));
                return;
            }
            if (!OVERRIDABLE_KEYWORDS.contains(keyword.toUpperCase(Locale.ROOT))) {
                // A symbolic argument of the PROC, which opened its scope and is no override.
                return;
            }
            if (direct.isEmpty()) {
                unresolvedOverrides.add(new JclOverrideMiss(line, keyword));
                return;
            }
            if (keyword.equalsIgnoreCase(PARM)) {
                // The PROC's first step takes it, and where that step calls a PROC of its own
                // the PARM carries on down to the first step that runs a program.
                Integer first = unqualifiedTarget(steps, direct);
                if (first == null) {
                    unresolvedOverrides.add(new JclOverrideMiss(line, keyword));
                    return;
                }
                steps.set(first, withParameter(steps.get(first), PARM, value));
                direct.subList(1, direct.size())
                        .forEach(at -> steps.set(at, withoutParm(steps.get(at))));
                return;
            }
            direct.forEach(at -> steps.set(at, withParameter(steps.get(at), keyword, value)));
        });
        // The overrides of one DD are written together, the concatenation entries under the
        // named one included, so they are applied together as the group they are.
        Map<String, List<JclDdStatement>> groups = new LinkedHashMap<>();
        for (JclDdStatement override : overrides) {
            groups.computeIfAbsent(override.ddName(), key -> new ArrayList<>()).add(override);
        }
        List<JclDdStatement> unplaced = new ArrayList<>();
        groups.forEach((written, group) -> {
            int dot = written.indexOf('.');
            Integer at = dot < 0 ? unqualifiedTarget(steps, direct)
                    : directAt.get(written.substring(0, dot));
            if (at == null) {
                group.forEach(override -> unresolvedOverrides.add(
                        new JclOverrideMiss(override.position().line(), override.ddName())));
                unplaced.addAll(group);
                return;
            }
            steps.set(at, withDds(steps.get(at), written.substring(dot + 1), group));
        });
        return new Applied(steps, unplaced);
    }

    /**
     * What the overrides of one PROC call came to: the PROC's steps, and the DD overrides no
     * step of it could take, which stay on the call step under the name the author wrote.
     */
    record Applied(List<JclStep> steps, List<JclDdStatement> unplaced) {
    }
}
