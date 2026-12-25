package me.koyere.lagxpert.config;

import me.koyere.lagxpert.LagXpert;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads and edits the plugin's YAML files without damaging them.
 *
 * A file with a syntax error is reported with its line and never written to; the
 * plugin runs on the bundled defaults meanwhile. Values are edited in the text of
 * the file, so the owner's comments and layout survive on every server version
 * (YamlConfiguration.save drops comments before 1.18).
 */
public final class YamlFiles {

    private static final Pattern KEY_LINE = Pattern.compile(
            "^( *)(\"(?:[^\"\\\\]|\\\\.)*\"|'(?:[^']|'')*'|[^\\s#\\-\"'\\[\\]{}][^#]*?|-[^\\s#][^#]*?)\\s*:(?:\\s+(.*))?$");
    private static final Pattern POSITION = Pattern.compile("line (\\d+), column (\\d+)");

    /** File name to "line 12: what is wrong", for files that could not be read. */
    private static final Map<String, String> broken = Collections.synchronizedMap(new TreeMap<>());

    private YamlFiles() {
    }

    // ─── Reading ────────────────────────────────────────────────────────

    /** Files that failed to parse the last time they were read, with the reason. */
    public static Map<String, String> getBrokenFiles() {
        synchronized (broken) {
            return new TreeMap<>(broken);
        }
    }

    public static boolean isBroken(String fileName) {
        return broken.containsKey(fileName);
    }

    /**
     * Loads a file from the plugin folder with the bundled file as its defaults.
     * When it is missing or broken, the bundled values are returned instead.
     */
    public static YamlConfiguration load(String fileName) {
        YamlConfiguration bundled = bundled(fileName);
        File file = new File(LagXpert.getInstance().getDataFolder(), fileName);
        if (!file.exists()) {
            broken.remove(fileName);
            return bundled;
        }
        try {
            YamlConfiguration config = parse(read(file));
            config.setDefaults(bundled);
            broken.remove(fileName);
            return config;
        } catch (InvalidConfigurationException | IOException e) {
            reportBroken(fileName, e);
            return bundled;
        }
    }

    /** Parses every configuration file and reports the ones with a syntax error. */
    public static void checkAll() {
        File folder = LagXpert.getInstance().getDataFolder();
        for (String name : ConfigMigrator.FILES) {
            File file = new File(folder, name);
            try {
                if (file.exists()) {
                    parse(read(file));
                }
                broken.remove(name);
            } catch (InvalidConfigurationException | IOException e) {
                reportBroken(name, e);
            }
        }
    }

    static void forgetBroken(String prefix) {
        synchronized (broken) {
            broken.keySet().removeIf(name -> name.startsWith(prefix));
        }
    }

    /** Remembers and logs a file that cannot be read. */
    static void reportBroken(String fileName, Exception error) {
        String reason = describe(error);
        if (!reason.equals(broken.put(fileName, reason))) {
            logger().severe(fileName + " has a mistake and was not loaded: " + reason);
            logger().severe("LagXpert uses its built-in values for this file until you fix it. "
                    + "The file itself was not changed. Then run /lagxpert reload.");
        }
    }

    /** The file as shipped in the jar; empty when the jar has none. */
    public static YamlConfiguration bundled(String resource) {
        try {
            String text = bundledText(resource);
            return text == null ? new YamlConfiguration() : parse(text);
        } catch (InvalidConfigurationException e) {
            logger().warning("Bundled " + resource + " is invalid: " + describe(e));
            return new YamlConfiguration();
        }
    }

    public static String bundledText(String resource) {
        try (InputStream in = YamlFiles.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                return null;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            for (int n; (n = in.read(buffer)) > 0; ) {
                out.write(buffer, 0, n);
            }
            return stripBom(new String(out.toByteArray(), StandardCharsets.UTF_8)).replace("\r\n", "\n");
        } catch (IOException e) {
            return null;
        }
    }

    public static String read(File file) throws IOException {
        return stripBom(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
    }

    private static String stripBom(String text) {
        return text.startsWith("\uFEFF") ? text.substring(1) : text;
    }

    public static YamlConfiguration parse(String text) throws InvalidConfigurationException {
        YamlConfiguration config = new YamlConfiguration();
        try {
            config.loadFromString(text);
        } catch (InvalidConfigurationException e) {
            throw e;
        } catch (RuntimeException e) {
            // Some parser errors are not wrapped by the server.
            throw new InvalidConfigurationException(e.getMessage(), e);
        }
        return config;
    }

    /** Turns a parser error into "line 12: what is wrong". */
    public static String describe(Exception error) {
        if (error instanceof IOException) {
            return "the file could not be read (" + error.getMessage() + ")";
        }
        String message = String.valueOf(error.getMessage());
        String line = null;
        Matcher matcher = POSITION.matcher(message);
        while (matcher.find()) {
            line = matcher.group(1);
        }
        String problem = "";
        for (String part : message.split("\n")) {
            String trimmed = part.trim();
            if (trimmed.isEmpty() || part.startsWith(" ") || trimmed.startsWith("in ")
                    || trimmed.startsWith("while ")) {
                continue;
            }
            problem = trimmed;
        }
        if (message.contains("\\t(TAB)")) {
            problem = "a tab is used for indentation, use spaces";
        }
        if (problem.isEmpty()) {
            problem = "invalid YAML";
        }
        return line == null ? problem : "line " + line + ": " + problem;
    }

    // ─── Writing ────────────────────────────────────────────────────────

    /**
     * Changes values in a file of the plugin folder. A null value removes the key.
     * Nothing is written when the file has a syntax error.
     */
    public static synchronized boolean update(String fileName, Map<String, Object> changes) {
        File file = new File(LagXpert.getInstance().getDataFolder(), fileName);
        try {
            String text = file.exists() ? read(file) : bundledText(fileName);
            if (text == null) {
                text = "";
            }
            String edited = edit(text, changes);
            if (!edited.equals(text) || !file.exists()) {
                write(file, edited);
            }
            return true;
        } catch (InvalidConfigurationException e) {
            reportBroken(fileName, e);
            return false;
        } catch (IOException e) {
            logger().severe("Could not save " + fileName + ": " + e.getMessage());
            return false;
        }
    }

    /** Replaces the file in one step, so a crash never leaves half a file behind. */
    public static void write(File file, String text) throws IOException {
        Path target = file.toPath().toAbsolutePath();
        Files.createDirectories(target.getParent());
        Path temp = Files.createTempFile(target.getParent(), file.getName(), ".tmp");
        try {
            Files.write(temp, text.getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /**
     * Returns the text with the given values changed and everything else untouched.
     * The result is parsed and compared; if the text edit went wrong for an unusual
     * layout, the file is rebuilt by the YAML library instead, which is always
     * correct but may lose comments.
     */
    public static String edit(String text, Map<String, Object> changes) throws InvalidConfigurationException {
        if (changes.isEmpty()) {
            return text;
        }
        YamlConfiguration expected = parse(text);
        for (Map.Entry<String, Object> change : changes.entrySet()) {
            expected.set(change.getKey(), change.getValue());
        }

        boolean windows = text.contains("\r\n");
        List<String> lines = new ArrayList<>(java.util.Arrays.asList(text.replace("\r\n", "\n").split("\n", -1)));
        for (Map.Entry<String, Object> change : changes.entrySet()) {
            for (Map.Entry<String, Object> leaf : leaves(change.getKey(), change.getValue()).entrySet()) {
                setInLines(lines, leaf.getKey(), leaf.getValue());
            }
        }
        String edited = String.join(windows ? "\r\n" : "\n", lines);
        try {
            if (sameValues(flatten(parse(edited)), flatten(expected))) {
                return edited;
            }
        } catch (InvalidConfigurationException ignored) {
            // Falls through to the library output.
        }
        return expected.saveToString();
    }

    private static Map<String, Object> leaves(String path, Object value) {
        Map<String, Object> result = new LinkedHashMap<>();
        Map<?, ?> children = value instanceof ConfigurationSection
                ? ((ConfigurationSection) value).getValues(false)
                : value instanceof Map ? (Map<?, ?>) value : null;
        if (children == null || children.isEmpty()) {
            result.put(path, children == null ? value : null);
            return result;
        }
        for (Map.Entry<?, ?> child : children.entrySet()) {
            result.putAll(leaves(path + "." + child.getKey(), child.getValue()));
        }
        return result;
    }

    /** Every value that is not a section, by its full path. */
    public static Map<String, Object> flatten(ConfigurationSection config) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : config.getValues(true).entrySet()) {
            if (!(entry.getValue() instanceof ConfigurationSection)) {
                values.put(entry.getKey(), entry.getValue());
            }
        }
        return values;
    }

    private static boolean sameValues(Map<String, Object> a, Map<String, Object> b) {
        if (!a.keySet().equals(b.keySet())) {
            return false;
        }
        for (Map.Entry<String, Object> entry : a.entrySet()) {
            if (!same(entry.getValue(), b.get(entry.getKey()))) {
                return false;
            }
        }
        return true;
    }

    /** Equality that treats 5, 5L and 5.0 as the same setting. */
    public static boolean same(Object a, Object b) {
        if (a instanceof Number && b instanceof Number) {
            return ((Number) a).doubleValue() == ((Number) b).doubleValue();
        }
        if (a instanceof List && b instanceof List) {
            List<?> first = (List<?>) a;
            List<?> second = (List<?>) b;
            if (first.size() != second.size()) {
                return false;
            }
            for (int i = 0; i < first.size(); i++) {
                if (!same(first.get(i), second.get(i))) {
                    return false;
                }
            }
            return true;
        }
        return Objects.equals(a, b);
    }

    // ─── Line editing ───────────────────────────────────────────────────

    /** A key and the lines that belong to it. */
    private static final class Node {
        final String path;
        final String head; // indentation, key and colon
        final String inline; // what follows the colon
        final int line;
        final int indent;
        int end; // exclusive, without trailing blank lines and comments
        boolean leaf; // has a value of its own, so deeper lines are not keys

        Node(String path, String head, String inline, int line, int indent) {
            this.path = path;
            this.head = head;
            this.inline = inline;
            this.line = line;
            this.indent = indent;
            this.end = line + 1;
            this.leaf = !inline.isEmpty() && !inline.startsWith("#");
        }
    }

    private static Map<String, Node> index(List<String> lines) {
        Map<String, Node> nodes = new LinkedHashMap<>();
        List<Node> open = new ArrayList<>();

        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            String trimmed = line.trim();
            int indent = 0;
            while (indent < line.length() && line.charAt(indent) == ' ') {
                indent++;
            }
            Node top = open.isEmpty() ? null : open.get(open.size() - 1);
            boolean insideValue = top != null && top.leaf && indent > top.indent;
            if (trimmed.isEmpty() || trimmed.equals("---") || (trimmed.startsWith("#") && !insideValue)) {
                continue;
            }

            boolean listItem = trimmed.equals("-") || trimmed.startsWith("- ");
            Matcher matcher = KEY_LINE.matcher(line);
            if (!insideValue && !listItem && matcher.matches()) {
                while (!open.isEmpty() && open.get(open.size() - 1).indent >= indent) {
                    open.remove(open.size() - 1);
                }
                String key = unquote(matcher.group(2).trim());
                String path = open.isEmpty() ? key : open.get(open.size() - 1).path + "." + key;
                String inline = matcher.group(3) == null ? "" : matcher.group(3).trim();
                Node node = new Node(path, line.substring(0, line.indexOf(':', matcher.end(2)) + 1),
                        inline, i, indent);
                nodes.put(path, node);
                open.add(node);
            } else if (listItem && top != null && !insideValue) {
                top.leaf = true;
            }
            for (Node node : open) {
                node.end = i + 1;
            }
        }
        return nodes;
    }

    private static void setInLines(List<String> lines, String path, Object value) {
        Map<String, Node> nodes = index(lines);
        Node node = nodes.get(path);

        if (value == null) {
            if (node != null) {
                lines.subList(node.line, node.end).clear();
            }
            return;
        }

        if (node != null) {
            List<String> replacement = render(node.head, node.indent, value, trailingComment(node.inline));
            lines.subList(node.line, node.end).clear();
            lines.addAll(node.line, replacement);
            return;
        }

        // Missing: add it under the deepest parent that exists.
        String[] parts = path.split("\\.");
        int depth = parts.length - 1;
        Node parent = null;
        while (depth > 0) {
            parent = nodes.get(String.join(".", java.util.Arrays.copyOf(parts, depth)));
            if (parent != null) {
                break;
            }
            depth--;
        }

        int indent = 0;
        int at = lines.size();
        if (parent != null) {
            indent = parent.indent + 2;
            for (Node child : nodes.values()) {
                if (child.line > parent.line && child.line < parent.end) {
                    indent = child.indent;
                    break;
                }
            }
            at = parent.end;
            if (parent.inline.startsWith("{}")) {
                lines.set(parent.line, lines.get(parent.line).replaceFirst("\\{}", "").replaceAll("\\s+$", ""));
            }
        } else {
            while (at > 0 && lines.get(at - 1).trim().isEmpty()) {
                at--;
            }
        }

        List<String> added = new ArrayList<>();
        for (int i = depth; i < parts.length - 1; i++) {
            added.add(spaces(indent) + key(parts[i]) + ":");
            indent += 2;
        }
        added.addAll(render(spaces(indent) + key(parts[parts.length - 1]) + ":", indent, value, ""));
        lines.addAll(at, added);
    }

    private static List<String> render(String head, int indent, Object value, String comment) {
        List<String> out = new ArrayList<>();
        if (value instanceof Collection) {
            Collection<?> items = (Collection<?>) value;
            if (items.isEmpty()) {
                out.add(head + " []" + comment);
                return out;
            }
            out.add(head + comment);
            for (Object item : items) {
                out.add(spaces(indent + 2) + "- " + scalar(item));
            }
            return out;
        }
        out.add(head + " " + scalar(value) + comment);
        return out;
    }

    private static String scalar(Object value) {
        if (value instanceof Number || value instanceof Boolean) {
            return String.valueOf(value);
        }
        String text = String.valueOf(value);
        StringBuilder out = new StringBuilder("\"");
        for (char c : text.toCharArray()) {
            switch (c) {
                case '"': out.append("\\\""); break;
                case '\\': out.append("\\\\"); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                case '\t': out.append("\\t"); break;
                default: out.append(c);
            }
        }
        return out.append('"').toString();
    }

    private static String key(String key) {
        return key.matches("[A-Za-z_][A-Za-z0-9_\\-]*") ? key : scalar(key);
    }

    private static String unquote(String key) {
        if (key.length() >= 2 && (key.startsWith("\"") || key.startsWith("'"))) {
            return key.substring(1, key.length() - 1);
        }
        return key;
    }

    /** The "# note" after an inline value with the spaces before it, ignoring # inside quotes. */
    private static String trailingComment(String inline) {
        char quote = 0;
        for (int i = 0; i < inline.length(); i++) {
            char c = inline.charAt(i);
            if (quote != 0) {
                if (c == '\\' && quote == '"') {
                    i++;
                } else if (c == quote) {
                    quote = 0;
                }
            } else if ((c == '"' || c == '\'') && i == 0) {
                quote = c;
            } else if (c == '#' && (i == 0 || Character.isWhitespace(inline.charAt(i - 1)))) {
                if (i == 0) {
                    return "  " + inline;
                }
                int start = i;
                while (Character.isWhitespace(inline.charAt(start - 1))) {
                    start--;
                }
                return inline.substring(start);
            }
        }
        return "";
    }

    private static String spaces(int count) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < count; i++) {
            out.append(' ');
        }
        return out.toString();
    }

    public static Logger logger() {
        LagXpert plugin = LagXpert.getInstance();
        return plugin != null ? plugin.getLogger() : Logger.getLogger("LagXpert");
    }
}
