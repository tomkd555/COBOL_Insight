package jp.cobolinsight.app.pipeline;

import jp.cobolinsight.core.semantic.CobolSemanticModel;
import jp.cobolinsight.core.source.AssetKind;
import jp.cobolinsight.core.source.CopyExpansionEntry;
import jp.cobolinsight.core.source.CopyInlineExpansion;
import jp.cobolinsight.core.source.ExpandedCopyLine;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

/** The inputs a cached parse result was computed from: the asset, its environment and the files it read. */
final class CacheInputs {

    private final SourceSet set;
    private final Map<String, SourceUnit> unitByPath = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    /**
     * The digests of what every program and every JCL file of this run is read against, memoised:
     * they hold for one run of one {@link SourceSet}, whose search paths, options and walk stay
     * as they are for the run.
     */
    private String cobolEnvironment;
    private String jclEnvironment;
    private List<String> allCopybooks;
    private final Map<String, String> contentByPath = new HashMap<>();

    CacheInputs(SourceSet set) {
        this.set = set;
        for (SourceUnit unit : set.units()) {
            unitByPath.put(Paths.normalisedKey(unit.absPath().toString()), unit);
        }
    }

    /** The files of the copybooks a program brought in, nested ones included, in name order. */
    static List<String> copybooksOf(CobolSemanticModel model) {
        TreeSet<String> paths = new TreeSet<>();
        for (CopyExpansionEntry expansion : model.copyExpansions()) {
            paths.add(expansion.copybookPath());
        }
        for (CopyInlineExpansion expansion : model.copyInlineExpansions()) {
            paths.add(expansion.copybookPath());
            for (ExpandedCopyLine line : expansion.lines()) {
                line.copybookPath().ifPresent(paths::add);
            }
        }
        return List.copyOf(paths);
    }

    /** Every file under the copybook search paths a COPY can resolve to. */
    List<String> allCopybooks() {
        if (allCopybooks == null) {
            TreeSet<String> paths = new TreeSet<>();
            for (Path directory : set.copybookSearchPaths()) {
                TreeSet<String> names = names(directory);
                for (String name : names == null ? List.<String>of() : names) {
                    paths.add(directory.toAbsolutePath().normalize().resolve(name).toString());
                }
            }
            allCopybooks = List.copyOf(paths);
        }
        return allCopybooks;
    }

    /** The asset's path, its bytes and the code page it is read in. */
    String ownKey(SourceUnit unit) {
        return unit.absPath() + "|" + contentOf(unit);
    }

    String cobolKey(SourceUnit unit) {
        if (cobolEnvironment == null) {
            StringBuilder environment = new StringBuilder();
            for (Path directory : set.copybookSearchPaths()) {
                environment.append(directory.toAbsolutePath().normalize()).append('{');
                listing(directory, environment);
                environment.append('}');
            }
            cobolEnvironment = Paths.sha256(environment.append(overrides())
                    .toString().getBytes(StandardCharsets.UTF_8));
        }
        return ownKey(unit) + "|" + cobolEnvironment;
    }

    String jclKey(SourceUnit unit) {
        if (jclEnvironment == null) {
            StringBuilder environment = new StringBuilder();
            set.unitsOf(AssetKind.JCL).forEach(jcl -> environment.append(jcl.relPath()).append('\n'));
            for (Path directory : set.options().procedureLibraryPaths()) {
                environment.append(directory.toAbsolutePath().normalize()).append('{');
                listing(directory, environment);
                environment.append('}');
            }
            jclEnvironment = Paths.sha256(environment.append(overrides())
                    .toString().getBytes(StandardCharsets.UTF_8));
        }
        return ownKey(unit) + "|" + jclEnvironment;
    }

    /**
     * The paths of the regular files under one directory, relative to it and in name order. The
     * content of a copybook stands in the dependencies of the programs that copy it.
     */
    private static void listing(Path directory, StringBuilder out) {
        TreeSet<String> names = names(directory);
        if (names == null) {
            out.append("unreadable");
            return;
        }
        for (String name : names) {
            out.append(name).append('\n');
        }
    }

    /**
     * The paths of the regular files under a directory, subdirectories included, relative to it
     * and in name order; null when it cannot be read.
     */
    static TreeSet<String> names(Path directory) {
        TreeSet<String> names = new TreeSet<>();
        try (Stream<Path> entries = Files.walk(directory)) {
            entries.filter(Files::isRegularFile)
                    .forEach(entry -> names.add(directory.relativize(entry).toString()));
        } catch (IOException | RuntimeException e) {
            return null;
        }
        return names;
    }

    private String overrides() {
        return new TreeMap<>(set.options().codepageOverrides()).toString();
    }

    /** The digest of the current content of the files a result read besides its own asset. */
    String digestOf(List<String> files) {
        if (files.isEmpty()) {
            return "";
        }
        StringBuilder text = new StringBuilder();
        for (String path : files) {
            // Many programs copy one copybook; its content is read once a run.
            String content = contentByPath.computeIfAbsent(path, key -> {
                try {
                    return contentOf(Path.of(key));
                } catch (InvalidPathException e) {
                    return "-";
                }
            });
            text.append(path).append('=').append(content).append('\n');
        }
        return Paths.sha256(text.toString().getBytes(StandardCharsets.UTF_8));
    }

    /**
     * A file's content and the code page it would be read in: from the bytes of the walk for an
     * asset of it, from the disk for any other file, and "-" for a file that cannot be read.
     */
    private String contentOf(Path path) {
        SourceUnit unit = unitByPath.get(Paths.normalisedKey(path.toString()));
        if (unit != null) {
            return contentOf(unit);
        }
        try {
            return Paths.sha256(Files.readAllBytes(path)) + ":"
                    + set.options().codepageOverrides().get(path.getFileName().toString());
        } catch (IOException | RuntimeException e) {
            return "-";
        }
    }

    private String contentOf(SourceUnit unit) {
        byte[] bytes = set.bytes().get(unit.relPath());
        return (bytes == null ? "-" : Paths.sha256(bytes)) + ":" + Decode.overrideOf(set, unit);
    }

    static void describeJars(Path directory, StringBuilder text) {
        TreeSet<Path> jars = new TreeSet<>();
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory, "*.jar")) {
            entries.forEach(jars::add);
        } catch (IOException | RuntimeException e) {
            text.append(directory).append(" -\n");
            return;
        }
        jars.forEach(jar -> describe(jar, text));
    }

    /** A file's path, size and time; for a directory, those of every file in it. */
    static void describe(Path path, StringBuilder text) {
        try (Stream<Path> files = Files.walk(path)) {
            for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
                BasicFileAttributes attributes =
                        Files.readAttributes(file, BasicFileAttributes.class);
                text.append(file).append(' ').append(attributes.size()).append(' ')
                        .append(attributes.lastModifiedTime().toMillis()).append('\n');
            }
        } catch (IOException | RuntimeException e) {
            text.append(path).append(" -\n");
        }
    }
}
