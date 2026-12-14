package jp.cobolinsight.frontend.jcl;

import jp.cobolinsight.core.jcl.JclDdStatement;
import jp.cobolinsight.core.jcl.JclExecKind;
import jp.cobolinsight.core.jcl.JclStep;
import jp.cobolinsight.core.source.SourcePosition;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static jp.cobolinsight.frontend.jcl.MapaJclParser.COND;
import static jp.cobolinsight.frontend.jcl.MapaJclParser.PARM;

/** Copies of a step with a parameter, the PARM or the DD statements an override names replaced. */
final class StepRewrites {

    private StepRewrites() {
    }

    /**
     * Where an unqualified DD override goes: the PROC's first step, and where that step calls a
     * PROC of its own, the first step of what that call expanded to. A DD statement cannot be
     * overridden onto a step that runs no program.
     */
    static Integer unqualifiedTarget(List<JclStep> steps, List<Integer> direct) {
        if (direct.isEmpty()) {
            return null;
        }
        int at = direct.get(0);
        while (steps.get(at).execKind() == JclExecKind.PROC) {
            String prefix = steps.get(at).name() + ".";
            int nested = -1;
            for (int below = at + 1; below < steps.size() && nested < 0; below++) {
                String name = steps.get(below).name();
                if (name.startsWith(prefix) && name.indexOf('.', prefix.length()) < 0) {
                    nested = below;
                }
            }
            if (nested < 0) {
                return null;
            }
            at = nested;
        }
        return at;
    }

    /** One EXEC parameter of a PROC step replaced by the value the call wrote for it. */
    static JclStep withParameter(JclStep step, String keyword, String value) {
        Map<String, String> parameters = new LinkedHashMap<>(step.parameters());
        parameters.put(keyword, value);
        Optional<String> condition = keyword.equalsIgnoreCase(COND)
                ? Optional.of(COND + "=" + value) : step.condition();
        return withParameters(step, condition, parameters, step.ddStatements());
    }

    /** A step whose PARM an unqualified PARM override on the call statement nullified. */
    static JclStep withoutParm(JclStep step) {
        if (!step.parameters().containsKey(PARM)) {
            return step;
        }
        Map<String, String> parameters = new LinkedHashMap<>(step.parameters());
        parameters.remove(PARM);
        return withParameters(step, step.condition(), parameters, step.ddStatements());
    }

    /**
     * One DD of a PROC step, and the concatenation under it, with the call's overrides written
     * in. The JCL Reference matches the overrides against the concatenation entry by entry, in
     * the order both are written: override i is merged into entry i, an entry no override was
     * written for stands as the PROC coded it, and an override past the last entry is
     * concatenated after it. A DD the PROC does not carry is added after the ones it does, its
     * own concatenation with it.
     *
     * <p>Each merged DD stands where the statement a reader would go to stands. An override
     * that supplied the data set name or the disposition says what the DD reads or writes, so
     * the row takes the override's line; an override of anything else leaves the row on the
     * PROC's line, which is still where the data set is named.
     */
    static JclStep withDds(JclStep step, String ddName,
            List<JclDdStatement> overrides) {
        List<JclDdStatement> dds = new ArrayList<>(step.ddStatements());
        int at = -1;
        for (int i = 0; i < dds.size() && at < 0; i++) {
            if (dds.get(i).ddName().equals(ddName) && dds.get(i).concatIndex() == 0) {
                at = i;
            }
        }
        if (at < 0) {
            for (int i = 0; i < overrides.size(); i++) {
                JclDdStatement override = overrides.get(i);
                dds.add(ddStatement(ddName, override.parameters(), override.inStreamData(), i,
                        override.position()));
            }
            return withParameters(step, step.condition(), step.parameters(), dds);
        }
        int end = at + 1;
        while (end < dds.size() && dds.get(end).ddName().equals(ddName)
                && dds.get(end).concatIndex() > 0) {
            end++;
        }
        List<JclDdStatement> written = new ArrayList<>();
        for (int i = 0; i < Math.max(end - at, overrides.size()); i++) {
            JclDdStatement entry = at + i < end ? dds.get(at + i) : null;
            JclDdStatement override = i < overrides.size() ? overrides.get(i) : null;
            if (override == null) {
                // No overriding statement was written for this entry, so it stands unchanged.
                written.add(entry);
                continue;
            }
            boolean namesTheData = JclParameters
                    .value(override.parameters(), JclParameters.DSN_KEYWORDS).isPresent()
                    || JclParameters.value(override.parameters(), "DISP").isPresent();
            written.add(ddStatement(ddName,
                    entry == null ? override.parameters()
                            : JclParameters.overridden(entry.parameters(),
                                    override.parameters()),
                    entry == null || !override.inStreamData().isEmpty()
                            ? override.inStreamData() : entry.inStreamData(),
                    i, entry == null || namesTheData
                            ? override.position() : entry.position()));
        }
        dds.subList(at, end).clear();
        dds.addAll(at, written);
        return withParameters(step, step.condition(), step.parameters(), dds);
    }

    /** The same step with those parameters and those DD statements, and nothing else changed. */
    private static JclStep withParameters(JclStep step, Optional<String> condition,
            Map<String, String> parameters, List<JclDdStatement> dds) {
        return new JclStep(step.name(), step.execKind(), step.target(), condition, dds,
                parameters, Optional.ofNullable(parameters.get(PARM))
                        .map(JclParameters::unquote),
                step.procStepName(), step.utility(), step.position());
    }

    /**
     * A DD statement built out of its parameters: the data set, the disposition, the SYSOUT
     * operand, whether it is a DUMMY and what it points back at all come from the same map, so
     * an override that changes the map changes every one of them.
     *
     * <p>{@code DSN=NULLFILE} names no data set at all, which is what DUMMY says too, and a DD
     * that says either of them holds no data set the model can name: neither the name nor the
     * data set is filled in, so nothing downstream takes NULLFILE for a data set of the site.
     * An override coding a DSN over a PROC's DUMMY says the DD does name one after all, so the
     * DUMMY keyword the merged map still carries no longer stands.
     */
    static JclDdStatement ddStatement(String ddName, Map<String, String> parameters,
            List<String> inStreamData, int concatIndex, SourcePosition position) {
        Optional<String> dsn = JclParameters.value(parameters, JclParameters.DSN_KEYWORDS)
                .map(JclParameters::unquote);
        Optional<String> disp = JclParameters.value(parameters, "DISP");
        boolean nullfile = dsn.filter(JclParameters.NULLFILE::equalsIgnoreCase).isPresent();
        boolean dummy = nullfile || parameters.containsKey("DUMMY") && dsn.isEmpty();
        dsn = nullfile ? Optional.empty() : dsn;
        return new JclDdStatement(ddName, dsn, dsn.flatMap(JclParameters::dataset), disp,
                disp.flatMap(JclParameters::disposition),
                JclParameters.value(parameters, "SYSOUT"), dummy, parameters,
                JclParameters.referbacks(parameters), inStreamData, concatIndex, position);
    }

    static <V> Map<String, V> merge(Map<String, V> base, Map<String, V> added) {
        Map<String, V> out = new LinkedHashMap<>(base);
        out.putAll(added);
        return out;
    }

    static SourcePosition position(String file, int line) {
        return new SourcePosition(file, Math.max(1, line), 1,
                SourcePosition.UNKNOWN_BYTE_OFFSET);
    }
}
