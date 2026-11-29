import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import java.util.stream.Stream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.*;

/**
 * JDK 21 source launcher. build/dependencies/pom.xml is the single source of truth for the JARs embedded in
 * plugins/plugin.eclipsectl.mcp.dependencies: this script derives Bundle-ClassPath (META-INF/MANIFEST.MF),
 * the JAR entries of bin.includes (build.properties) and the library entries of .classpath from its artifactItems,
 * in the same order. Export-Package and every other header or property are left untouched.
 */
public class SyncDependencyClasspath {
    static final String POM = "build/dependencies/pom.xml";
    static final String BUNDLE_PREFIX = "${bundle.dir}/";
    static final int MANIFEST_LINE_BYTES = 72;
    static final Pattern PROPERTY = Pattern.compile("\\$\\{([^}]+)}");
    static final Pattern LIB_ENTRY = Pattern.compile("^\\s*<classpathentry\\b[^>]*\\bkind=\"lib\"[^>]*\\bpath=\"[^\"]+\\.jar\"[^>]*/>\\s*$");

    record Library(String coordinates, String path) {}

    public static void main(String[] args) {
        try {
            boolean check = false;
            Path root = Path.of(".");
            for (int i = 0; i < args.length; i++) {
                if (args[i].equals("--check")) check = true;
                else if (args[i].equals("--root") && i + 1 < args.length) root = Path.of(args[++i]);
                else throw new IllegalArgumentException("Usage: java scripts/SyncDependencyClasspath.java [--check] [--root path]");
            }
            sync(root, check);
        } catch (Exception e) {
            System.err.println("Dependency classpath: " + e.getMessage());
            System.exit(1);
        }
    }

    static void sync(Path root, boolean check) throws Exception {
        var pom = parse(root.resolve(POM));
        Path bundle = bundleDirectory(root, pom.properties());
        List<Library> libraries = pom.libraries();
        var output = new LinkedHashMap<Path, String>();
        output.put(Path.of("META-INF/MANIFEST.MF"), manifest(read(bundle.resolve("META-INF/MANIFEST.MF")), libraries));
        output.put(Path.of("build.properties"), buildProperties(read(bundle.resolve("build.properties")), libraries));
        output.put(Path.of(".classpath"), classpath(read(bundle.resolve(".classpath")), libraries));
        var stale = new ArrayList<String>();
        for (var entry : output.entrySet()) {
            Path path = bundle.resolve(entry.getKey());
            String original = Files.readString(path, StandardCharsets.UTF_8);
            if (normalized(original).equals(entry.getValue())) continue;
            if (check) stale.add(root.relativize(path).toString().replace('\\', '/'));
            else Files.writeString(path, original.contains("\r\n") ? entry.getValue().replace("\n", "\r\n") : entry.getValue(),
                    StandardCharsets.UTF_8);
        }
        require(stale.isEmpty(), "Out of date: " + String.join(", ", stale) + ". Run java scripts/SyncDependencyClasspath.java");
        System.out.println("Dependency classpath " + (check ? "verified" : "synchronized") + ": " + libraries.size()
                + " embedded JARs from " + POM + ".");
        reportFilesOnDisk(bundle, libraries);
    }

    record Pom(Map<String, String> properties, List<Library> libraries) {}

    static Pom parse(Path path) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        Document document = factory.newDocumentBuilder().parse(path.toFile());
        var properties = new LinkedHashMap<String, String>();
        for (Element block : children(document.getDocumentElement(), "properties"))
            for (Node node = block.getFirstChild(); node != null; node = node.getNextSibling())
                if (node instanceof Element e) properties.put(e.getTagName(), e.getTextContent().strip());
        var libraries = new ArrayList<Library>();
        var coordinates = new HashSet<String>();
        var versionless = new HashMap<String, String>();
        var paths = new HashSet<String>();
        NodeList items = document.getElementsByTagName("artifactItem");
        require(items.getLength() > 0, "No artifactItem found in " + POM);
        for (int i = 0; i < items.getLength(); i++) {
            var item = (Element) items.item(i);
            String groupId = resolve(text(item, "groupId", null), properties);
            String artifactId = resolve(text(item, "artifactId", null), properties);
            String version = resolve(text(item, "version", null), properties);
            String classifier = resolve(text(item, "classifier", ""), properties);
            String type = resolve(text(item, "type", "jar"), properties);
            String directory = text(item, "outputDirectory", null);
            String id = groupId + ":" + artifactId + (classifier.isEmpty() ? "" : ":" + classifier);
            require(type.equals("jar"), id + ": only jar artifacts can be embedded (type " + type + ")");
            require(directory.startsWith(BUNDLE_PREFIX), id + ": outputDirectory must start with " + BUNDLE_PREFIX);
            String folder = resolve(directory.substring(BUNDLE_PREFIX.length()), properties).replaceAll("/+$", "");
            require(folder.matches("[A-Za-z0-9._-]+(/[A-Za-z0-9._-]+)*") && !folder.equals("target")
                    && !folder.startsWith("target/") && Arrays.stream(folder.split("/")).noneMatch(s -> s.equals("..") || s.equals(".")),
                    id + ": invalid bundle folder " + folder);
            String file = resolve(text(item, "destFileName", artifactId + "-" + version + (classifier.isEmpty() ? "" : "-" + classifier) + ".jar"), properties);
            String previous = versionless.putIfAbsent(id, version);
            require(previous == null, id + " is listed twice (" + previous + " and " + version + ")");
            require(coordinates.add(id + ":" + version), id + ":" + version + " is listed twice");
            String jar = folder + "/" + file;
            require(paths.add(jar), jar + " is the destination of two artifactItems");
            libraries.add(new Library(id + ":" + version, jar));
        }
        return new Pom(properties, libraries);
    }

    static Path bundleDirectory(Path root, Map<String, String> properties) {
        String value = properties.get("bundle.dir");
        String prefix = "${project.basedir}/";
        require(value != null && value.startsWith(prefix), "Property bundle.dir must start with " + prefix);
        Path bundle = root.resolve(POM).getParent().resolve(value.substring(prefix.length())).normalize();
        require(Files.isRegularFile(bundle.resolve("META-INF/MANIFEST.MF")), "bundle.dir does not point to a bundle: " + bundle);
        return bundle;
    }

    static List<Element> children(Element parent, String name) {
        var result = new ArrayList<Element>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling())
            if (node instanceof Element e && e.getTagName().equals(name)) result.add(e);
        return result;
    }

    static String text(Element item, String name, String fallback) {
        var values = children(item, name);
        if (values.isEmpty()) {
            require(fallback != null, "artifactItem without " + name);
            return fallback;
        }
        return values.get(0).getTextContent().strip();
    }

    static String resolve(String value, Map<String, String> properties) {
        for (int depth = 0; depth < 10; depth++) {
            Matcher matcher = PROPERTY.matcher(value);
            if (!matcher.find()) return value;
            var result = new StringBuilder();
            do {
                String replacement = properties.get(matcher.group(1));
                require(replacement != null, "Undefined property ${" + matcher.group(1) + "} in " + POM);
                matcher.appendReplacement(result, Matcher.quoteReplacement(replacement));
            } while (matcher.find());
            value = matcher.appendTail(result).toString();
        }
        throw new IllegalArgumentException("Property cycle while resolving " + value);
    }

    /** Replaces the Bundle-ClassPath header, wrapping lines at 72 bytes as the JAR manifest format requires. */
    static String manifest(String text, List<Library> libraries) {
        List<String> lines = new ArrayList<>(Arrays.asList(text.split("\n", -1)));
        int start = -1;
        for (int i = 0; i < lines.size(); i++)
            if (lines.get(i).regionMatches(true, 0, "Bundle-ClassPath:", 0, 17)) {
                require(start < 0, "Bundle-ClassPath is declared twice in MANIFEST.MF");
                start = i;
            }
        require(start >= 0, "MANIFEST.MF has no Bundle-ClassPath header");
        int end = start + 1;
        while (end < lines.size() && lines.get(end).startsWith(" ")) end++;
        var header = new ArrayList<String>();
        for (int i = 0; i < libraries.size(); i++) {
            String value = libraries.get(i).path() + (i + 1 < libraries.size() ? "," : "");
            header.addAll(wrap(i == 0 ? "Bundle-ClassPath: " + value : " " + value));
        }
        lines.subList(start, end).clear();
        lines.addAll(start, header);
        String result = String.join("\n", lines);
        return result.endsWith("\n") ? result : result + "\n";
    }

    static List<String> wrap(String line) {
        var result = new ArrayList<String>();
        byte[] bytes = line.getBytes(StandardCharsets.UTF_8);
        require(bytes.length == line.length(), "Non-ASCII JAR path: " + line.strip());
        int limit = MANIFEST_LINE_BYTES;
        while (line.length() > limit) {
            result.add(line.substring(0, limit));
            line = " " + line.substring(limit);
        }
        result.add(line);
        return result;
    }

    /** Keeps the non-JAR entries of bin.includes (META-INF/ ...) and appends the embedded JARs. */
    static String buildProperties(String text, List<Library> libraries) {
        List<String> lines = new ArrayList<>(Arrays.asList(text.split("\n", -1)));
        int start = -1;
        for (int i = 0; i < lines.size(); i++)
            if (lines.get(i).matches("bin\\.includes\\s*[=:].*")) start = i;
        require(start >= 0, "build.properties has no bin.includes property");
        int end = start;
        var value = new StringBuilder();
        while (true) {
            String line = lines.get(end).strip();
            boolean continued = line.endsWith("\\");
            value.append(continued ? line.substring(0, line.length() - 1) : line);
            end++;
            if (!continued || end >= lines.size()) break;
        }
        String raw = value.substring(value.indexOf(lines.get(start).contains("=") ? "=" : ":") + 1);
        var entries = new ArrayList<String>();
        for (String entry : raw.split(","))
            if (!entry.isBlank() && !entry.strip().endsWith(".jar")) entries.add(entry.strip());
        libraries.forEach(library -> entries.add(library.path()));
        String prefix = "bin.includes = ";
        var block = new ArrayList<String>();
        for (int i = 0; i < entries.size(); i++)
            block.add((i == 0 ? prefix : " ".repeat(prefix.length())) + entries.get(i) + (i + 1 < entries.size() ? ",\\" : ""));
        lines.subList(start, end).clear();
        lines.addAll(start, block);
        String result = String.join("\n", lines);
        return result.endsWith("\n") ? result : result + "\n";
    }

    /** Replaces the JAR library entries of .classpath, keeping containers, sources and the output folder. */
    static String classpath(String text, List<Library> libraries) {
        List<String> lines = new ArrayList<>(Arrays.asList(text.split("\n", -1)));
        int insert = -1;
        String indent = "  ";
        for (int i = 0; i < lines.size(); i++) {
            if (!LIB_ENTRY.matcher(lines.get(i)).matches()) continue;
            if (insert < 0) {
                insert = i;
                indent = lines.get(i).substring(0, lines.get(i).indexOf('<'));
            }
            lines.remove(i--);
        }
        if (insert < 0)
            for (int i = 0; i < lines.size() && insert < 0; i++)
                if (lines.get(i).strip().equals("</classpath>")) insert = i;
        require(insert >= 0, ".classpath has no </classpath> element");
        var block = new ArrayList<String>();
        for (Library library : libraries)
            block.add(indent + "<classpathentry exported=\"true\" kind=\"lib\" path=\"" + library.path() + "\"/>");
        lines.addAll(insert, block);
        return String.join("\n", lines);
    }

    /** Informational only: never deletes anything. */
    static void reportFilesOnDisk(Path bundle, List<Library> libraries) throws IOException {
        var expected = new HashSet<String>();
        libraries.forEach(library -> expected.add(library.path()));
        long missing = libraries.stream().filter(library -> !Files.isRegularFile(bundle.resolve(library.path()))).count();
        var unlisted = new TreeMap<String, Long>();
        try (Stream<Path> files = Files.walk(bundle)) {
            for (Path file : files.filter(Files::isRegularFile).filter(p -> p.toString().endsWith(".jar")).toList()) {
                String relative = bundle.relativize(file).toString().replace('\\', '/');
                if (!relative.startsWith("target/") && !expected.contains(relative)) unlisted.put(relative, Files.size(file));
            }
        }
        if (missing > 0)
            System.out.println(missing + " listed JARs are not downloaded yet: run ./mvnw -B -f " + POM + " validate");
        if (unlisted.isEmpty()) return;
        System.out.printf(Locale.ROOT, "%d JARs on disk are not on the classpath (%s); the bootstrap removes them:%n",
                unlisted.size(), megabytes(unlisted.values().stream().mapToLong(Long::longValue).sum()));
        var usedFolders = new HashSet<String>();
        expected.forEach(path -> usedFolders.add(path.substring(0, path.indexOf('/'))));
        var unusedFolders = new TreeMap<String, long[]>();
        unlisted.forEach((path, size) -> {
            String folder = path.contains("/") ? path.substring(0, path.indexOf('/')) : "";
            if (!folder.isEmpty() && !usedFolders.contains(folder)) {
                long[] counts = unusedFolders.computeIfAbsent(folder, f -> new long[2]);
                counts[0]++;
                counts[1] += size;
            } else System.out.println("  " + path);
        });
        unusedFolders.forEach((folder, counts) ->
                System.out.println("  " + folder + "/ (" + counts[0] + " JARs, " + megabytes(counts[1]) + ", folder not used)"));
    }

    static String megabytes(long bytes) { return String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0); }

    static String read(Path path) throws IOException { return normalized(Files.readString(path, StandardCharsets.UTF_8)); }

    static String normalized(String text) { return text.replace("\r\n", "\n"); }

    static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }
}
