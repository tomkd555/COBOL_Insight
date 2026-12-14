package jp.cobolinsight.frontend.jcl;

import jp.cobolinsight.core.finding.Finding;
import jp.cobolinsight.core.finding.FindingLevel;
import jp.cobolinsight.core.jcl.JclDdStatement;
import jp.cobolinsight.core.jcl.JclExecKind;
import jp.cobolinsight.core.jcl.JclMemberMiss;
import jp.cobolinsight.core.jcl.JclOverrideMiss;
import jp.cobolinsight.core.jcl.JclStep;
import jp.cobolinsight.core.source.DecodedSource;
import jp.cobolinsight.core.spi.JclMemberResolver;
import jp.cobolinsight.frontend.jcl.RawJcl.RawDd;
import jp.cobolinsight.frontend.jcl.RawJcl.RawInclude;
import jp.cobolinsight.frontend.jcl.RawJcl.RawItem;
import jp.cobolinsight.frontend.jcl.RawJcl.RawProc;
import jp.cobolinsight.frontend.jcl.RawJcl.RawStep;
import jp.cobolinsight.frontend.jcl.SourceWalk.Walk;
import jp.cobolinsight.frontend.jcl.ProcOverrides.Applied;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static jp.cobolinsight.frontend.jcl.MapaJclParser.MAX_PROC_DEPTH;
import static jp.cobolinsight.frontend.jcl.MapaJclParser.PARM;
import static jp.cobolinsight.frontend.jcl.MapaJclParser.SYSTEM_SYMBOLS;
import static jp.cobolinsight.frontend.jcl.MapaJclParser.resolveSymbols;
import static jp.cobolinsight.frontend.jcl.SourceWalk.walk;
import static jp.cobolinsight.frontend.jcl.StepRewrites.ddStatement;
import static jp.cobolinsight.frontend.jcl.StepRewrites.merge;
import static jp.cobolinsight.frontend.jcl.StepRewrites.position;

/** Expands one job into steps, reading catalogued PROCs and INCLUDE members on the way. */
final class Expansion {

    /** Why an expansion was left undone, as the diagnostic puts it. */
    private static final String SELF_CALL = "入れ子で自分自身を呼び出す";
    private static final String TOO_DEEP = "入れ子が深すぎる";

    private final JclMemberResolver members;
    private final SchedulerMarkers markers;
    private final boolean forceSegmented;
    /** Members walked for this file, shared by every job of it. */
    private final Map<String, Walk> loaded;
    private final Set<String> memberPaths = new LinkedHashSet<>();
    private final List<Finding> diagnostics = new ArrayList<>();
    /** The members being expanded, so one that calls itself is stopped at the second turn. */
    private final Deque<String> expanding = new ArrayDeque<>();
    /** Symbols nothing gave a value to, once each and in the order they were met. */
    private final Set<String> unresolvedSymbols = new LinkedHashSet<>();
    /** Overrides the expansion had no step or no DD to put. */
    private final List<JclOverrideMiss> unresolvedOverrides = new ArrayList<>();
    private final ProcOverrides overrides = new ProcOverrides(unresolvedOverrides);
    private final List<JclMemberMiss> missingMembers = new ArrayList<>();

    Expansion(JclMemberResolver members, SchedulerMarkers markers, boolean forceSegmented,
            Map<String, Walk> loaded) {
        this.members = members;
        this.markers = markers;
        this.forceSegmented = forceSegmented;
        this.loaded = loaded;
    }

    List<String> members() {
        return List.copyOf(memberPaths);
    }

    List<Finding> diagnostics() {
        return diagnostics;
    }

    List<String> unresolvedSymbols() {
        return List.copyOf(unresolvedSymbols);
    }

    List<JclOverrideMiss> unresolvedOverrides() {
        return List.copyOf(unresolvedOverrides);
    }

    List<JclMemberMiss> missingMembers() {
        return List.copyOf(missingMembers);
    }

    /**
     * A member the library does not hold, or holds and nothing could read. The expansion carries
     * on without it, so this is what the model has instead of the member's own statements: one
     * entry for each statement that named it, whether or not another statement named it too.
     */
    private void missing(String kind, String member, int line) {
        missingMembers.add(new JclMemberMiss(line, kind, member));
    }

    List<JclStep> expandItems(List<RawItem> items, String namePrefix, String file,
            Map<String, String> scope, Map<String, RawProc> procs, int depth) {
        List<JclStep> out = new ArrayList<>();
        Map<String, RawProc> visible = procs;
        for (RawItem item : items) {
            if (item instanceof RawStep step) {
                expandStep(out, step, namePrefix, file, scope, visible, depth);
            } else if (item instanceof RawInclude include) {
                if (depth >= MAX_PROC_DEPTH) {
                    notExpanded(include.member(), include.line(), file, TOO_DEEP);
                    continue;
                }
                String name = resolve(include.member(), scope);
                JclModelListener member = load(name, include.line(), file);
                if (member == null) {
                    missing(JclMemberMiss.INCLUDE, name, include.line());
                    continue;
                }
                if (enter(name, include.line(), file)) {
                    used(member);
                    scope.putAll(member.symbols());
                    // A PROC the member defines stands for the statements after the INCLUDE
                    // as well, the way an in-stream PROC written there would.
                    visible = merge(visible, member.procs());
                    out.addAll(expandItems(member.items(), namePrefix, member.sourceFile(),
                            scope, visible, depth + 1));
                    expanding.pop();
                }
            }
        }
        return out;
    }

    private void expandStep(List<JclStep> out, RawStep step, String namePrefix, String file,
            Map<String, String> scope, Map<String, RawProc> procs, int depth) {
        String name = namePrefix.isEmpty() ? step.name() : namePrefix + "." + step.name();
        Optional<String> procStepName =
                namePrefix.isEmpty() ? Optional.empty() : Optional.of(step.name());
        String target = resolve(step.target(), scope);
        List<JclDdStatement> dds = ddStatements(step.ddStatements(), file, scope);
        // An INCLUDE written after an EXEC adds the member's DD statements to that step; the
        // steps the member holds, if any, follow the whole of what the EXEC itself runs.
        List<JclStep> included = new ArrayList<>();
        for (String memberName : step.includes()) {
            String resolved = resolve(memberName, scope);
            JclModelListener member = load(resolved, step.line(), file);
            if (member == null) {
                missing(JclMemberMiss.INCLUDE, resolved, step.line());
                continue;
            }
            if (!enter(resolved, step.line(), file)) {
                continue;
            }
            used(member);
            dds.addAll(ddStatements(member.memberDds(), member.sourceFile(), scope));
            if (depth < MAX_PROC_DEPTH) {
                included.addAll(expandItems(member.items(), namePrefix, member.sourceFile(),
                        scope, merge(procs, member.procs()), depth + 1));
            } else {
                notExpanded(resolved, step.line(), file, TOO_DEEP);
            }
            expanding.pop();
        }
        Map<String, String> parameters = resolveValues(step.parameters(), scope);
        // The DD statements written under an EXEC PGM are the step's own. Under an EXEC that
        // calls a PROC they are overrides of the PROC's steps, and belong to the call step
        // only while the PROC is not expanded and there is nowhere else to put them.
        Call call = step.execPgm() ? Call.NONE
                : expandCall(step, name, target, file, scope, procs, depth);
        boolean expanded = call.expanded();
        Applied applied = expanded
                ? overrides.applyOverrides(call.body(), name, dds, parameters, step.line())
                : new Applied(List.of(), List.of());
        if (!expanded && !step.execPgm()) {
            overrides.unplaced(dds, parameters, step.line());
        }
        out.add(new JclStep(name, step.execPgm() ? JclExecKind.PGM : JclExecKind.PROC, target,
                Optional.ofNullable(step.condition()),
                expanded ? applied.unplaced() : dds, parameters,
                Optional.ofNullable(parameters.get(PARM)).map(JclParameters::unquote),
                procStepName, Optional.empty(), position(file, step.line())));
        // The steps of the PROC run where the EXEC that calls it stands, so they come before
        // the steps an INCLUDE written under that EXEC contributes.
        out.addAll(applied.steps());
        out.addAll(included);
    }

    /**
     * What a PROC call expanded to. {@code expanded} says a PROC was found and read, which is
     * what tells the caller its DD statements were overrides rather than DD statements of its
     * own; a PROC of no steps at all is expanded all the same.
     */
    private record Call(boolean expanded, List<JclStep> body) {

        static final Call NONE = new Call(false, List.of());
    }

    /** Reads the PROC a call step invokes, and expands its body under the call step's name. */
    private Call expandCall(RawStep step, String name, String target, String file,
            Map<String, String> scope, Map<String, RawProc> procs, int depth) {
        if (depth >= MAX_PROC_DEPTH) {
            notExpanded(target, step.line(), file, TOO_DEEP);
            return Call.NONE;
        }
        RawProc proc = procs.get(target);
        Map<String, RawProc> visible = procs;
        if (proc == null) {
            JclModelListener source = load(target, step.line(), file);
            if (source == null) {
                missing(JclMemberMiss.PROC, target, step.line());
                return Call.NONE;
            }
            // The member was read, so it belongs to this job whether or not it turned out to
            // hold the PROC: reading it again for its own diagnostics would report it twice.
            used(source);
            proc = source.procNamed(target);
            if (proc == null) {
                return Call.NONE;
            }
            visible = merge(procs, source.procs());
            scope = merge(scope, source.symbols());
        }
        if (!enter(target, step.line(), file)) {
            return Call.NONE;
        }
        Map<String, String> inner = new LinkedHashMap<>(scope);
        proc.defaults().forEach((key, value) -> inner.put(key, resolve(value, inner)));
        Map<String, String> caller = scope;
        step.procArguments().forEach((key, value) -> inner.put(key, resolve(value, caller)));
        List<JclStep> body =
                expandItems(proc.items(), name, proc.sourceFile(), inner, visible, depth + 1);
        expanding.pop();
        return new Call(true, body);
    }

    List<JclDdStatement> ddStatements(List<RawDd> raw, String file,
            Map<String, String> scope) {
        List<JclDdStatement> out = new ArrayList<>();
        for (RawDd dd : raw) {
            out.add(ddStatement(resolve(dd.ddName(), scope),
                    resolveValues(dd.parameters(), scope), dd.inStreamData(), dd.concatIndex(),
                    position(file, dd.line())));
        }
        return out;
    }

    /** Every value of a parameter map with the symbols of that scope resolved in it. */
    Map<String, String> resolveValues(Map<String, String> parameters,
            Map<String, String> scope) {
        Map<String, String> out = new LinkedHashMap<>();
        parameters.forEach((keyword, value) -> out.put(keyword, resolve(value, scope)));
        return out;
    }

    /** The OUTPUT statements of a job with the symbols of that scope resolved in them. */
    Map<String, Map<String, String>> resolveOutputStatements(
            Map<String, Map<String, String>> statements, Map<String, String> scope) {
        Map<String, Map<String, String>> out = new LinkedHashMap<>();
        statements.forEach((name, parameters) ->
                out.put(resolve(name, scope), resolveValues(parameters, scope)));
        return out;
    }

    /** Resolves the symbols of one string, taking note of those the scope cannot answer. */
    String resolve(String text, Map<String, String> scope) {
        return resolveSymbols(text, scope, this::unresolved);
    }

    /**
     * One symbol nothing gave a value to. A system symbol z/OS sets itself, a scheduler token
     * the pre-pass put a name in place of, and a variable a scheduler directive declares are
     * none of them missing: no SET statement of the job is meant to set any of them.
     */
    private void unresolved(String name) {
        String symbol = "&" + name;
        if (!SYSTEM_SYMBOLS.contains(symbol) && !markers.declares(name)
                && markers.restore(symbol).equals(symbol)) {
            unresolvedSymbols.add(symbol);
        }
    }

    /** Takes note that a member's content reached the model, which is what an edge records. */
    private void used(JclModelListener member) {
        memberPaths.add(member.sourceFile());
    }

    /** Whether the member may be expanded here, or is already being expanded further up. */
    private boolean enter(String member, int line, String file) {
        if (expanding.contains(member)) {
            notExpanded(member, line, file, SELF_CALL);
            return false;
        }
        expanding.push(member);
        return true;
    }

    /** One expansion left undone, which the model then does without. */
    private void notExpanded(String member, int line, String file, String reason) {
        diagnostics.add(Finding.of(Finding.JCL_SYNTAX_RULE_ID, FindingLevel.WARNING,
                line + " 行のメンバー " + markers.restore(member) + " は" + reason
                        + "ため展開しません。",
                position(file, line)));
    }

    /** Reads a catalogued PROC or an INCLUDE member through the resolver, once per file. */
    private JclModelListener load(String member, int line, String file) {
        if (loaded.containsKey(member)) {
            Walk cached = loaded.get(member);
            return cached == null ? null : cached.listener();
        }
        Walk walk = null;
        try {
            Optional<DecodedSource> found = members.resolve(member);
            if (found.isPresent()) {
                walk = walk(found.get().text(), found.get().path(), markers, forceSegmented);
                diagnostics.addAll(walk.findings());
            }
        } catch (RuntimeException e) {
            // An unreadable member leaves the call unexpanded rather than failing the whole
            // job: the steps written in the job itself are still worth having.
            walk = null;
        }
        loaded.put(member, walk);
        return walk == null ? null : walk.listener();
    }

}
