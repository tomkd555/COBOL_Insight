package jp.cobolinsight.app.pipeline;

import jp.cobolinsight.app.EngineWiring;
import jp.cobolinsight.core.source.AssetKind;
import jp.cobolinsight.core.source.DecodedSource;
import jp.cobolinsight.core.spi.CharsetProvider;
import jp.cobolinsight.core.spi.JclMemberResolver;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * Where a JCL's PROC and INCLUDE members are looked up: the JCL's own directory first, then
 * anywhere the walk found JCL, then the directories {@code --proc-path} names. The walk takes
 * assets wherever they sit, so no fixed layout can be assumed, and a member outside the asset
 * folder is decoded here with the same code-page detection as every other asset.
 */
final class JclMembers {

    /** The extensions a member file may carry, tried in this order after the bare name. */
    private static final List<String> SUFFIXES =
            List.of("", ".jcl", ".JCL", ".proc", ".PROC", ".prc", ".PRC", ".inc", ".INC");

    private final SourceSet set;
    private final Map<String, List<SourceUnit>> unitsByMemberName = new HashMap<>();
    /** Keyed the way {@link Persist} keys the same paths, so both agree on one spelling. */
    private final Map<String, String> relPathByAbsPath =
            new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private final Map<String, Optional<DecodedSource>> fromLibraries = new LinkedHashMap<>();

    JclMembers(SourceSet set) {
        this.set = set;
        for (SourceUnit unit : set.unitsOf(AssetKind.JCL)) {
            unitsByMemberName.computeIfAbsent(memberNameOf(unit.fileName()),
                    key -> new ArrayList<>()).add(unit);
            relPathByAbsPath.put(Paths.normalisedKey(unit.absPath().toString()),
                    unit.relPath());
        }
    }

    /** The asset a finding's file names, empty when the walk never saw that file. */
    Optional<String> relPathOf(String file) {
        try {
            return Optional.ofNullable(relPathByAbsPath.get(Paths.normalisedKey(file)));
        } catch (InvalidPathException e) {
            return Optional.empty();
        }
    }

    JclMemberResolver forUnit(SourceUnit unit) {
        Path directory = unit.absPath().getParent();
        return memberName -> resolve(memberName, directory);
    }

    private Optional<DecodedSource> resolve(String memberName, Path directory) {
        List<SourceUnit> candidates =
                unitsByMemberName.getOrDefault(memberNameOf(memberName), List.of());
        DecodedSource anywhere = null;
        for (SourceUnit candidate : candidates) {
            DecodedSource decoded = set.decoded().get(candidate.relPath());
            if (decoded == null) {
                continue;
            }
            if (candidate.absPath().getParent() != null
                    && candidate.absPath().getParent().equals(directory)) {
                return Optional.of(decoded);
            }
            if (anywhere == null) {
                anywhere = decoded;
            }
        }
        return anywhere != null ? Optional.of(anywhere)
                : fromLibraries.computeIfAbsent(memberNameOf(memberName),
                        key -> fromLibraries(memberName, key));
    }

    /**
     * The member file under a {@code --proc-path} directory. The name is tried as the JCL
     * wrote it and in upper case, because a case-sensitive filesystem answers only to the
     * spelling on disk, and a candidate that cannot be read leaves the search to carry on.
     */
    private Optional<DecodedSource> fromLibraries(String written, String uppercase) {
        CharsetProvider charsets = EngineWiring.charsetProvider();
        Set<String> names = new LinkedHashSet<>(List.of(written, uppercase));
        for (Path library : set.options().procedureLibraryPaths()) {
            for (String name : names) {
                for (String suffix : SUFFIXES) {
                    Path candidate = library.resolve(name + suffix);
                    if (!Files.isRegularFile(candidate)) {
                        continue;
                    }
                    Optional<DecodedSource> decoded = read(charsets, candidate);
                    if (decoded.isPresent()) {
                        return decoded;
                    }
                }
            }
        }
        return Optional.empty();
    }

    private Optional<DecodedSource> read(CharsetProvider charsets, Path candidate) {
        try {
            byte[] bytes = Files.readAllBytes(candidate);
            String override = set.options().codepageOverrides()
                    .get(candidate.getFileName().toString());
            String path = candidate.toString();
            return Optional.of(override == null ? charsets.decode(path, bytes)
                    : charsets.decode(path, bytes, override));
        } catch (IOException | IllegalArgumentException e) {
            // aislop-ignore-next-line ai-slop/console-leftover -- user-facing warning written to stderr by the CLI
            System.err.println("警告: " + candidate + " を読み込めませんでした（"
                    + Failures.describe(e) + "）。このメンバーは展開しません。");
            return Optional.empty();
        }
    }

    /** A member is named by the file name without its extension, whatever its case. */
    private static String memberNameOf(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return (dot <= 0 ? fileName : fileName.substring(0, dot)).toUpperCase(Locale.ROOT);
    }
}
