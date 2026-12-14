package jp.cobolinsight.analysis.linker;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** The system utilities and service entry points the linker reads from its resources. */
final class SystemPrograms {

    private SystemPrograms() {
    }

    /** The resource listing the EXEC PGM= targets that are system utilities, not applications. */
    private static final String UTILITIES_RESOURCE = "utilities.txt";

    /**
     * EXEC PGM= targets that are system utilities rather than application programs: the sort
     * products, the IEB/IDC/IEH utilities, IEFBR14, the Db2 utilities and the TSO batch monitor
     * under which a Db2 program is run. Read once from {@link #UTILITIES_RESOURCE}.
     */
    static final Set<String> EXTERNAL_UTILITIES = readUtilities();

    private static Set<String> readUtilities() {
        Set<String> names = new TreeSet<>();
        try (InputStream in = CallGraphLinker.class.getResourceAsStream(UTILITIES_RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("missing resource: " + UTILITIES_RESOURCE);
            }
            BufferedReader reader =
                    new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                String name = line.strip();
                if (!name.isEmpty() && !name.startsWith("#")) {
                    names.add(name.toUpperCase(Locale.ROOT));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("failed to read " + UTILITIES_RESOURCE, e);
        }
        return Set.copyOf(names);
    }

    /** The resource listing the CALL targets that are entry points of a system service. */
    private static final String SERVICES_RESOURCE = "services.txt";

    /** Service entry point, or a prefix written {@code PREFIX*}, to the middleware that owns it. */
    static final Map<String, String> SYSTEM_SERVICES = readServices();

    private static Map<String, String> readServices() {
        Map<String, String> services = new TreeMap<>();
        try (InputStream in = CallGraphLinker.class.getResourceAsStream(SERVICES_RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("missing resource: " + SERVICES_RESOURCE);
            }
            BufferedReader reader =
                    new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                String entry = line.strip();
                int equals = entry.indexOf('=');
                if (!entry.isEmpty() && !entry.startsWith("#") && equals > 0) {
                    services.put(entry.substring(0, equals).strip().toUpperCase(Locale.ROOT),
                            entry.substring(equals + 1).strip());
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("failed to read " + SERVICES_RESOURCE, e);
        }
        return Map.copyOf(services);
    }
}
