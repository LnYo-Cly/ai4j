package io.github.lnyocly.ai4j.tool;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Lightweight Java 8 {@code .gitignore} / {@code .ignore} / {@code .rgignore} matcher
 * used by the pure-Java streaming fallback of {@link RipgrepSearchEngine}.
 */
final class GitIgnoreMatcher {

    private static final List<String> IGNORE_FILE_NAMES = Arrays.asList(".gitignore", ".ignore", ".rgignore");

    private final Path root;
    private final Map<Path, List<Rule>> dirRulesCache = new HashMap<Path, List<Rule>>();

    GitIgnoreMatcher(Path root) {
        this.root = root == null ? null : root.toAbsolutePath().normalize();
    }

    boolean isIgnored(Path target, boolean isDirectory) {
        if (root == null || target == null) {
            return false;
        }
        Path normalized = target.toAbsolutePath().normalize();
        if (!normalized.startsWith(root) || normalized.equals(root)) {
            return false;
        }

        List<Path> ancestorDirs = collectDirsFromRoot(normalized);
        boolean ignored = false;
        for (Path dir : ancestorDirs) {
            List<Rule> rules = loadRulesForDir(dir);
            if (rules.isEmpty()) {
                continue;
            }
            Path rel = dir.relativize(normalized);
            String relForward = rel.toString().replace('\\', '/');
            Path namePart = normalized.getFileName();
            String fileName = namePart == null ? relForward : namePart.toString();
            for (Rule rule : rules) {
                if (rule.directoryOnly && !isDirectory) {
                    continue;
                }
                if (rule.matches(relForward, fileName)) {
                    ignored = !rule.negated;
                }
            }
        }
        return ignored;
    }

    private List<Path> collectDirsFromRoot(Path normalizedTarget) {
        List<Path> chain = new ArrayList<Path>();
        Path current = normalizedTarget.getParent();
        while (current != null && current.startsWith(root)) {
            chain.add(current);
            if (current.equals(root)) {
                break;
            }
            current = current.getParent();
        }
        List<Path> rootToLeaf = new ArrayList<Path>(chain.size());
        for (int i = chain.size() - 1; i >= 0; i--) {
            rootToLeaf.add(chain.get(i));
        }
        return rootToLeaf;
    }

    private List<Rule> loadRulesForDir(Path dir) {
        List<Rule> cached = dirRulesCache.get(dir);
        if (cached != null) {
            return cached;
        }
        List<Rule> rules = new ArrayList<Rule>();
        for (String name : IGNORE_FILE_NAMES) {
            Path ignoreFile = dir.resolve(name);
            if (!Files.isRegularFile(ignoreFile)) {
                continue;
            }
            try {
                List<String> lines = Files.readAllLines(ignoreFile, StandardCharsets.UTF_8);
                for (String rawLine : lines) {
                    Rule parsed = parseRule(rawLine);
                    if (parsed != null) {
                        rules.add(parsed);
                    }
                }
            } catch (IOException ignored) {
                // Ignore unreadable ignore files
            }
        }
        dirRulesCache.put(dir, rules);
        return rules;
    }

    static Rule parseRule(String rawLine) {
        if (rawLine == null) {
            return null;
        }
        String line = stripTrailingUnescapedSpaces(rawLine);
        if (line.isEmpty() || line.startsWith("#")) {
            return null;
        }
        boolean negated = false;
        if (line.startsWith("!")) {
            negated = true;
            line = line.substring(1);
        } else if (line.startsWith("\\#") || line.startsWith("\\!")) {
            line = line.substring(1);
        }
        if (line.isEmpty()) {
            return null;
        }
        boolean directoryOnly = false;
        if (line.endsWith("/")) {
            directoryOnly = true;
            while (line.endsWith("/")) {
                line = line.substring(0, line.length() - 1);
            }
        }
        if (line.isEmpty()) {
            return null;
        }
        boolean anchored = false;
        if (line.startsWith("/")) {
            anchored = true;
            line = line.substring(1);
        } else if (line.indexOf('/') >= 0) {
            anchored = true;
        }
        if (line.isEmpty()) {
            return null;
        }
        Pattern compiled = compileGlobRegex(line, anchored);
        return new Rule(negated, directoryOnly, anchored, compiled);
    }

    private static String stripTrailingUnescapedSpaces(String s) {
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == '\r') {
            end--;
        }
        while (end > 0 && s.charAt(end - 1) == ' ') {
            if (end >= 2 && s.charAt(end - 2) == '\\') {
                return s.substring(0, end - 2) + " ";
            }
            end--;
        }
        return s.substring(0, end);
    }

    static Pattern compileGlobRegex(String glob, boolean anchored) {
        StringBuilder regex = new StringBuilder();
        regex.append('^');
        if (!anchored) {
            // Matches either basename directly or any nested path segment
            regex.append("(?:.*/)?");
        }
        int i = 0;
        int len = glob.length();
        while (i < len) {
            char c = glob.charAt(i);
            if (c == '*') {
                if (i + 1 < len && glob.charAt(i + 1) == '*') {
                    i += 2;
                    if (i < len && glob.charAt(i) == '/') {
                        regex.append("(?:.*/)?");
                        i++;
                    } else {
                        regex.append(".*");
                    }
                } else {
                    regex.append("[^/]*");
                    i++;
                }
            } else if (c == '?') {
                regex.append("[^/]");
                i++;
            } else if (c == '[') {
                int close = glob.indexOf(']', i + 1);
                if (close > i + 1) {
                    String body = glob.substring(i + 1, close);
                    if (body.startsWith("!")) {
                        body = "^" + body.substring(1);
                    }
                    regex.append('[').append(body).append(']');
                    i = close + 1;
                } else {
                    regex.append("\\[");
                    i++;
                }
            } else if ("\\.^$+(){}|".indexOf(c) >= 0) {
                regex.append('\\').append(c);
                i++;
            } else {
                regex.append(c);
                i++;
            }
        }
        regex.append('$');
        return Pattern.compile(regex.toString());
    }

    static final class Rule {
        final boolean negated;
        final boolean directoryOnly;
        final boolean anchored;
        final Pattern pattern;

        Rule(boolean negated, boolean directoryOnly, boolean anchored, Pattern pattern) {
            this.negated = negated;
            this.directoryOnly = directoryOnly;
            this.anchored = anchored;
            this.pattern = pattern;
        }

        boolean matches(String relativeForwardPath, String fileName) {
            if (!anchored && pattern.matcher(fileName).matches()) {
                return true;
            }
            return pattern.matcher(relativeForwardPath).matches();
        }
    }
}
