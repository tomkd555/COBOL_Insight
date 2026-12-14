package jp.cobolinsight.app.pipeline;

import jp.cobolinsight.app.pipeline.ParseCache.Entry;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static jp.cobolinsight.app.pipeline.ParseCache.FORMAT;

/** The parse cache file: a header naming its format and engine, then one record per entry. */
final class ParseCacheFile {

    private ParseCacheFile() {
    }

    /**
     * Reads the entries of {@code file} into those of {@code root} and those of other folders;
     * false when the file was written in another format or by another engine.
     */
    static boolean read(Path file, String engine, String root, Map<String, Entry> ours,
            Map<String, List<Entry>> others) throws IOException {
        try (InputStream stream = new BufferedInputStream(Files.newInputStream(file));
                DataInputStream in = new DataInputStream(stream)) {
            if (!FORMAT.equals(in.readUTF()) || !engine.equals(in.readUTF())) {
                return false;
            }
            int count = in.readInt();
            for (int i = 0; i < count; i++) {
                String entryRoot = in.readUTF();
                String relPath = in.readUTF();
                String key = in.readUTF();
                // Counts and lengths come from the file, so nothing is sized from them ahead of
                // the bytes that back them: a damaged count runs out of bytes and reads as empty.
                int dependencyCount = in.readInt();
                List<String> dependencies = new ArrayList<>();
                for (int d = 0; d < dependencyCount; d++) {
                    dependencies.add(in.readUTF());
                }
                String dependencyDigest = in.readUTF();
                int length = in.readInt();
                if (length < 0) {
                    throw new IOException("a negative length");
                }
                byte[] value = in.readNBytes(length);
                if (value.length != length) {
                    throw new EOFException();
                }
                Entry entry = new Entry(relPath, key, dependencies, dependencyDigest, value, null);
                entry.checksum = in.readUTF();
                if (entryRoot.equals(root)) {
                    ours.put(relPath, entry);
                } else {
                    others.computeIfAbsent(entryRoot, r -> new ArrayList<>()).add(entry);
                }
            }
        }
        return true;
    }

    /**
     * Writes the entries by folder through a temporary file of the same folder moved into place,
     * so a reader never meets half a file.
     */
    static void write(Path file, String engine, Map<String, List<Entry>> all) {
        Path temporary = null;
        try {
            temporary = Files.createTempFile(file.toAbsolutePath().getParent(),
                    "." + file.getFileName(), ".tmp");
            try (OutputStream stream = new BufferedOutputStream(Files.newOutputStream(temporary));
                    DataOutputStream out = new DataOutputStream(stream)) {
                out.writeUTF(FORMAT);
                out.writeUTF(engine);
                out.writeInt(all.values().stream().mapToInt(List::size).sum());
                for (Map.Entry<String, List<Entry>> byRoot : all.entrySet()) {
                    for (Entry entry : byRoot.getValue()) {
                        out.writeUTF(byRoot.getKey());
                        out.writeUTF(entry.relPath);
                        out.writeUTF(entry.key);
                        out.writeInt(entry.dependencies.size());
                        for (String dependency : entry.dependencies) {
                            out.writeUTF(dependency);
                        }
                        out.writeUTF(entry.dependencyDigest);
                        out.writeInt(entry.value.length);
                        out.write(entry.value);
                        out.writeUTF(entry.checksum);
                    }
                }
            }
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | RuntimeException e) {
            // The scan's result is in the project file already; without a cache the next scan
            // parses everything, and nothing else is lost.
            try {
                if (temporary != null) {
                    Files.deleteIfExists(temporary);
                }
            } catch (IOException ignored) {
                // Nothing more to do about a temporary file that will not go.
            }
        }
    }
}
