package io.github.lnyocly.ai4j.coding.workspace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Reads and writes workspace-scoped project instruction files ({@code AGENTS.md}, {@code CLAUDE.md},
 * {@code .ai4j/AGENTS.md}, and optional {@code .ai4j/SYSTEM.md}).
 *
 * <p>Strictly scoped to the active workspace root — never loads global home-directory instruction files.</p>
 */
public class AgentsMdStore {

    private static final String FILE_NAME = "AGENTS.md";
    private static final String CLAUDE_FILE_NAME = "CLAUDE.md";
    private static final String FALLBACK_DIR = ".agents";
    private static final String AI4J_DIR = ".ai4j";
    private static final String SYSTEM_OVERRIDE_FILE = "SYSTEM.md";
    private static final int MAX_INSTRUCTION_CHARS = 32000;

    private final WorkspaceContext workspaceContext;

    public AgentsMdStore(WorkspaceContext workspaceContext) {
        this.workspaceContext = workspaceContext;
    }

    /**
     * Resolve the path where AGENTS.md lives (or will be created).
     *
     * @return the resolved path, preferring an existing file
     */
    public Path resolveAgentsMdPath() {
        Path root = workspaceContext.getRoot();
        Path primary = root.resolve(FILE_NAME);
        if (Files.exists(primary)) {
            return primary;
        }
        Path fallback = root.resolve(FALLBACK_DIR).resolve(FILE_NAME);
        if (Files.exists(fallback)) {
            return fallback;
        }
        Path ai4jLocal = root.resolve(AI4J_DIR).resolve(FILE_NAME);
        if (Files.exists(ai4jLocal)) {
            return ai4jLocal;
        }
        return primary;
    }

    /**
     * Read all distinct workspace-scoped project instruction files in deterministic priority order:
     * {@code AGENTS.md} (or {@code .agents/AGENTS.md}), {@code CLAUDE.md}, and {@code .ai4j/AGENTS.md}.
     * Returned map keys are XML-friendly section tags ({@code agents_md}, {@code claude_md}, {@code ai4j_agents_md}).
     */
    public Map<String, String> readProjectInstructionFiles() {
        Map<String, String> sections = new LinkedHashMap<String, String>();
        Path root = workspaceContext.getRoot();
        Path primary = resolveAgentsMdPath();
        String primaryContent = readClippedQuietly(primary);
        if (!primaryContent.isEmpty()) {
            sections.put("agents_md", primaryContent);
        }

        Path claudeFile = root.resolve(CLAUDE_FILE_NAME);
        if (Files.isRegularFile(claudeFile)) {
            String claudeContent = readClippedQuietly(claudeFile);
            if (!claudeContent.isEmpty() && !claudeContent.equals(primaryContent)) {
                sections.put("claude_md", claudeContent);
            }
        }

        Path ai4jAgents = root.resolve(AI4J_DIR).resolve(FILE_NAME);
        if (Files.isRegularFile(ai4jAgents) && !ai4jAgents.toAbsolutePath().normalize().equals(primary.toAbsolutePath().normalize())) {
            String extra = readClippedQuietly(ai4jAgents);
            if (!extra.isEmpty() && !extra.equals(primaryContent)) {
                sections.put("ai4j_agents_md", extra);
            }
        }
        return sections;
    }

    /**
     * Read optional workspace-scoped {@code .ai4j/SYSTEM.md} project prompt override/addendum.
     */
    public String readSystemPromptOverride() {
        Path file = workspaceContext.getRoot().resolve(AI4J_DIR).resolve(SYSTEM_OVERRIDE_FILE);
        return readClippedQuietly(file);
    }

    private static String readClippedQuietly(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            return "";
        }
        try {
            String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8).trim();
            if (text.length() > MAX_INSTRUCTION_CHARS) {
                return text.substring(0, MAX_INSTRUCTION_CHARS) + "\n...(truncated)";
            }
            return text;
        } catch (IOException ignored) {
            return "";
        }
    }

    /**
     * Read the current AGENTS.md content.
     *
     * @return the file content, or empty string if the file does not exist
     */
    public String read() throws IOException {
        Path file = resolveAgentsMdPath();
        if (!Files.exists(file)) {
            return "";
        }
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
    }

    /**
     * Check whether an AGENTS.md file currently exists.
     */
    public boolean exists() {
        return Files.exists(resolveAgentsMdPath());
    }

    /**
     * Overwrite AGENTS.md with the given content.
     *
     * @param content the full content to write
     * @return the path that was written
     */
    public Path write(String content) throws IOException {
        Path file = resolveAgentsMdPath();
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        byte[] bytes = (content == null ? "" : content).getBytes(StandardCharsets.UTF_8);
        Files.write(file, bytes,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
        return file;
    }

    /**
     * Append text to the end of AGENTS.md, creating the file if needed.
     *
     * @param text the text to append
     * @return the path that was written
     */
    public Path append(String text) throws IOException {
        Path file = resolveAgentsMdPath();
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        String existing = "";
        if (Files.exists(file)) {
            existing = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        }
        String separator = existing.isEmpty() || existing.endsWith("\n") ? "" : "\n";
        String toWrite = separator + (text == null ? "" : text);
        Files.write(file, toWrite.getBytes(StandardCharsets.UTF_8),
                StandardOpenOption.CREATE, StandardOpenOption.APPEND, StandardOpenOption.WRITE);
        return file;
    }
}
