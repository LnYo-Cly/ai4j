package io.github.lnyocly.ai4j.cli.rpc;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Multi-root skill discovery and DeepSeek Harness-style append-only {@code <skill_content>}
 * slash-token injector.
 *
 * <p>Discovery priority (earlier wins on duplicate names; never throws on duplicates):
 * <ol>
 *   <li>{@code <workspace>/.ai4j/skills}</li>
 *   <li>{@code <workspace>/.agents/skills}</li>
 *   <li>{@code <workspace>/.claude/skills}</li>
 *   <li>{@code ~/.ai4j/skills}</li>
 *   <li>{@code ~/.agents/skills}</li>
 *   <li>{@code ~/.claude/skills}</li>
 * </ol></p>
 */
final class SkillSlashInjector {

    private static final Pattern SLASH_TOKEN_PATTERN = Pattern.compile(
            "(?:^|\\s)/([A-Za-z0-9][A-Za-z0-9._:-]*)(?=$|\\s|[,.;:!?\\)\\]\\}])");

    static final class SkillEntry {
        final String name;
        final String description;
        final String path;
        final String directory;
        final String source;
        final boolean modelInvocable;
        final String inlineContent;

        SkillEntry(String name,
                   String description,
                   String path,
                   String directory,
                   String source,
                   boolean modelInvocable,
                   String inlineContent) {
            this.name = name;
            this.description = description == null ? "" : description;
            this.path = path;
            this.directory = directory;
            this.source = source == null ? "workspace" : source;
            this.modelInvocable = modelInvocable;
            this.inlineContent = inlineContent;
        }

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("name", name);
            m.put("description", description);
            if (path != null) {
                m.put("path", path);
            }
            if (directory != null) {
                m.put("directory", directory);
            }
            m.put("source", source);
            m.put("modelInvocable", Boolean.valueOf(modelInvocable));
            if (inlineContent != null) {
                m.put("inlineContent", inlineContent);
            }
            return m;
        }
    }

    static final class InjectionResult {
        final List<SkillEntry> matchedSkills;
        final String injectedXml;
        final List<Path> readableRoots;
        final Map<String, String> perSkillXml;

        InjectionResult(List<SkillEntry> matchedSkills,
                        String injectedXml,
                        List<Path> readableRoots,
                        Map<String, String> perSkillXml) {
            this.matchedSkills = matchedSkills;
            this.injectedXml = injectedXml;
            this.readableRoots = readableRoots;
            this.perSkillXml = perSkillXml;
        }

        boolean hasInjections() {
            return matchedSkills != null && !matchedSkills.isEmpty();
        }
    }

    private final Path workspacePath;
    private final Path userHomePath;

    SkillSlashInjector(Path workspacePath) {
        this(workspacePath, Paths.get(System.getProperty("user.home", ".")));
    }

    SkillSlashInjector(Path workspacePath, Path userHomePath) {
        this.workspacePath = workspacePath == null ? null : workspacePath.toAbsolutePath().normalize();
        this.userHomePath = userHomePath == null ? null : userHomePath.toAbsolutePath().normalize();
    }

    List<SkillEntry> discoverSkills() {
        return discoverSkills(Collections.<Map<String, Object>>emptyList());
    }

    List<SkillEntry> discoverSkills(List<Map<String, Object>> fallbackExtraSkills) {
        Map<String, SkillEntry> byLowerName = new LinkedHashMap<String, SkillEntry>();
        if (workspacePath != null) {
            scanRoot(workspacePath.resolve(".ai4j").resolve("skills"), "workspace:.ai4j", byLowerName);
            scanRoot(workspacePath.resolve(".agents").resolve("skills"), "workspace:.agents", byLowerName);
            scanRoot(workspacePath.resolve(".claude").resolve("skills"), "workspace:.claude", byLowerName);
        }
        if (userHomePath != null) {
            scanRoot(userHomePath.resolve(".ai4j").resolve("skills"), "user:.ai4j", byLowerName);
            scanRoot(userHomePath.resolve(".agents").resolve("skills"), "user:.agents", byLowerName);
            scanRoot(userHomePath.resolve(".claude").resolve("skills"), "user:.claude", byLowerName);
        }
        if (fallbackExtraSkills != null) {
            for (Map<String, Object> raw : fallbackExtraSkills) {
                if (raw == null || raw.get("name") == null) {
                    continue;
                }
                String name = String.valueOf(raw.get("name")).trim();
                if (name.isEmpty()) {
                    continue;
                }
                String key = name.toLowerCase(Locale.ROOT);
                if (byLowerName.containsKey(key)) {
                    continue;
                }
                String desc = raw.get("description") == null ? "" : String.valueOf(raw.get("description")).trim();
                String path = raw.get("path") == null ? null : String.valueOf(raw.get("path")).trim();
                String dir = raw.get("directory") == null ? null : String.valueOf(raw.get("directory")).trim();
                if (dir == null && path != null && !path.isEmpty()) {
                    Path parent = Paths.get(path).getParent();
                    if (parent != null) {
                        dir = parent.toAbsolutePath().normalize().toString();
                    }
                }
                String src = raw.get("source") == null ? "plugin" : String.valueOf(raw.get("source")).trim();
                boolean invocable = !Boolean.FALSE.equals(raw.get("modelInvocable"));
                String inline = raw.get("inlineContent") instanceof String ? (String) raw.get("inlineContent") : null;
                byLowerName.put(key, new SkillEntry(name, desc, path, dir, src, invocable, inline));
            }
        }
        Set<String> excluded = resolveExcludedSkills();
        if (!excluded.isEmpty()) {
            for (String ex : excluded) byLowerName.remove(ex);
        }
        return new ArrayList<SkillEntry>(byLowerName.values());
    }

    private static Set<String> resolveExcludedSkills() {
        String raw = System.getenv("AI4J_EXCLUDE_SKILLS");
        if (raw == null || raw.trim().isEmpty()) return Collections.emptySet();
        Set<String> out = new java.util.LinkedHashSet<String>();
        for (String part : raw.split("[,;\\s]+")) {
            String t = part.trim().toLowerCase(Locale.ROOT);
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    List<Map<String, Object>> toApiList(List<SkillEntry> skills) {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        if (skills == null) {
            return list;
        }
        for (SkillEntry s : skills) {
            if (s == null) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("name", s.name);
            row.put("description", s.description);
            row.put("path", s.path == null ? "" : s.path);
            if (s.directory != null) {
                row.put("directory", s.directory);
            }
            row.put("source", s.source);
            row.put("modelInvocable", Boolean.valueOf(s.modelInvocable));
            list.add(row);
        }
        return list;
    }

    InjectionResult scanAndBuildInjection(String rawPrompt, List<SkillEntry> discoveredSkills) {
        if (rawPrompt == null || rawPrompt.trim().isEmpty()
                || discoveredSkills == null || discoveredSkills.isEmpty()) {
            return new InjectionResult(
                    Collections.<SkillEntry>emptyList(),
                    "",
                    Collections.<Path>emptyList(),
                    Collections.<String, String>emptyMap()
            );
        }
        Map<String, SkillEntry> index = new LinkedHashMap<String, SkillEntry>();
        for (SkillEntry entry : discoveredSkills) {
            if (entry != null && entry.name != null && !entry.name.trim().isEmpty()) {
                index.put(entry.name.trim().toLowerCase(Locale.ROOT), entry);
            }
        }

        Matcher matcher = SLASH_TOKEN_PATTERN.matcher(rawPrompt);
        Set<String> seenKeys = new LinkedHashSet<String>();
        List<SkillEntry> matched = new ArrayList<SkillEntry>();
        List<Path> readableRoots = new ArrayList<Path>();
        Map<String, String> perSkillXml = new LinkedHashMap<String, String>();
        StringBuilder combined = new StringBuilder();

        while (matcher.find()) {
            String token = matcher.group(1);
            if (token == null || token.trim().isEmpty()) {
                continue;
            }
            String key = token.trim().toLowerCase(Locale.ROOT);
            if (!seenKeys.add(key)) {
                continue;
            }
            SkillEntry entry = index.get(key);
            if (entry == null) {
                continue;
            }
            String body = loadSkillBody(entry);
            if (body == null || body.trim().isEmpty()) {
                continue;
            }
            String xml = renderCanonicalSkillXml(entry, body.trim());
            matched.add(entry);
            perSkillXml.put(entry.name, xml);
            if (entry.directory != null && !entry.directory.trim().isEmpty()) {
                try {
                    Path dir = Paths.get(entry.directory).toAbsolutePath().normalize();
                    if (Files.isDirectory(dir) && !readableRoots.contains(dir)) {
                        readableRoots.add(dir);
                    }
                } catch (Exception ignored) {
                }
            }
            if (combined.length() > 0) {
                combined.append("\n");
            }
            combined.append(xml);
        }
        return new InjectionResult(matched, combined.toString(), readableRoots, perSkillXml);
    }

    static String renderCanonicalSkillXml(SkillEntry entry, String body) {
        String baseDir = entry.directory == null ? "" : entry.directory;
        StringBuilder sb = new StringBuilder();
        sb.append("<skill_content name=\"").append(escapeXmlAttr(entry.name)).append("\">\n");
        sb.append("<skill_resources>\n");
        sb.append("Base directory for this skill: ").append(baseDir).append("\n");
        sb.append("Resolve relative paths mentioned by this skill against the base directory before using them. Load referenced resources only as needed.\n");
        sb.append("</skill_resources>\n");
        sb.append(body).append("\n");
        sb.append("</skill_content>");
        return sb.toString();
    }

    static String loadSkillBody(SkillEntry entry) {
        if (entry == null) {
            return null;
        }
        if (entry.inlineContent != null && !entry.inlineContent.trim().isEmpty()) {
            return stripFrontmatter(entry.inlineContent);
        }
        if (entry.path == null || entry.path.trim().isEmpty()) {
            return null;
        }
        try {
            Path p = Paths.get(entry.path);
            if (!Files.isRegularFile(p)) {
                return null;
            }
            String raw = new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
            return stripFrontmatter(raw);
        } catch (Exception ignored) {
            return null;
        }
    }

    private void scanRoot(Path rootDir, String sourceLabel, Map<String, SkillEntry> byLowerName) {
        if (rootDir == null || !Files.isDirectory(rootDir)) {
            return;
        }
        final List<Path> foundFiles = new ArrayList<Path>();
        try {
            Files.walkFileTree(rootDir, EnumSet.noneOf(FileVisitOption.class), 3, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    Path fn = file.getFileName();
                    if (fn != null && "SKILL.md".equalsIgnoreCase(fn.toString())) {
                        foundFiles.add(file.toAbsolutePath().normalize());
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ignored) {
        }
        Collections.sort(foundFiles, new Comparator<Path>() {
            @Override
            public int compare(Path a, Path b) {
                return a.toString().compareToIgnoreCase(b.toString());
            }
        });
        for (Path skillFile : foundFiles) {
            SkillEntry parsed = parseSkillFile(skillFile, sourceLabel);
            if (parsed == null) {
                continue;
            }
            String key = parsed.name.toLowerCase(Locale.ROOT);
            if (!byLowerName.containsKey(key)) {
                byLowerName.put(key, parsed);
            }
        }
    }

    private static SkillEntry parseSkillFile(Path skillFile, String sourceLabel) {
        try {
            String content = new String(Files.readAllBytes(skillFile), StandardCharsets.UTF_8);
            Map<String, String> fm = parseFrontmatter(content);
            Path parentDir = skillFile.getParent();
            Path parentName = parentDir == null ? null : parentDir.getFileName();
            String dirName = parentName != null ? parentName.toString() : "";
            String name = fm.get("name");
            if (name == null || name.trim().isEmpty()) {
                name = dirName;
            }
            if (name == null || name.trim().isEmpty()) {
                return null;
            }
            String desc = fm.get("description");
            if (desc == null) {
                desc = "";
            }
            boolean modelInvocable = true;
            String disableVal = fm.get("disable-model-invocation");
            if ("true".equalsIgnoreCase(disableVal)) {
                modelInvocable = false;
            }
            String invocableVal = fm.get("model-invocable");
            if (invocableVal == null) {
                invocableVal = fm.get("modelInvocable");
            }
            if (invocableVal == null) {
                invocableVal = fm.get("model_invocable");
            }
            if ("false".equalsIgnoreCase(invocableVal)) {
                modelInvocable = false;
            }
            String dirPath = parentDir == null ? null : parentDir.toAbsolutePath().normalize().toString();
            return new SkillEntry(
                    name.trim(),
                    desc.trim(),
                    skillFile.toAbsolutePath().normalize().toString(),
                    dirPath,
                    sourceLabel,
                    modelInvocable,
                    null
            );
        } catch (Exception ignored) {
            return null;
        }
    }

    static Map<String, String> parseFrontmatter(String content) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        if (content == null) {
            return out;
        }
        String normalized = content.replace("\r\n", "\n");
        if (!normalized.startsWith("---\n") && !"---".equals(normalized.trim())) {
            return out;
        }
        int end = normalized.indexOf("\n---", 3);
        if (end < 0) {
            return out;
        }
        String block = normalized.substring(4, end);
        String[] lines = block.split("\n");
        String currentKey = null;
        StringBuilder currentVal = new StringBuilder();
        for (String line : lines) {
            if (line.startsWith(" ") || line.startsWith("\t")) {
                if (currentKey != null) {
                    if (currentVal.length() > 0) {
                        currentVal.append(' ');
                    }
                    currentVal.append(line.trim());
                }
                continue;
            }
            if (currentKey != null) {
                out.put(currentKey, unquote(currentVal.toString().trim()));
                currentKey = null;
                currentVal.setLength(0);
            }
            int colon = line.indexOf(':');
            if (colon > 0) {
                String k = line.substring(0, colon).trim();
                String v = line.substring(colon + 1).trim();
                if (!k.isEmpty()) {
                    currentKey = k;
                    if (!"|".equals(v) && !">".equals(v) && !">-".equals(v) && !"|-".equals(v)) {
                        currentVal.append(v);
                    }
                }
            }
        }
        if (currentKey != null) {
            out.put(currentKey, unquote(currentVal.toString().trim()));
        }
        return out;
    }

    static String stripFrontmatter(String content) {
        if (content == null) {
            return "";
        }
        String normalized = content.replace("\r\n", "\n");
        if (!normalized.startsWith("---\n")) {
            return normalized.trim();
        }
        int end = normalized.indexOf("\n---", 3);
        if (end < 0) {
            return normalized.trim();
        }
        int after = end + 4;
        if (after < normalized.length() && normalized.charAt(after) == '\n') {
            after++;
        }
        return normalized.substring(after).trim();
    }

    private static String unquote(String val) {
        if (val == null || val.length() < 2) {
            return val == null ? "" : val;
        }
        if ((val.startsWith("\"") && val.endsWith("\"")) || (val.startsWith("'") && val.endsWith("'"))) {
            return val.substring(1, val.length() - 1);
        }
        return val;
    }

    private static String escapeXmlAttr(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
