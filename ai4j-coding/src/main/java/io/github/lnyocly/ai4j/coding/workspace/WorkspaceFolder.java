package io.github.lnyocly.ai4j.coding.workspace;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Additional source folder attached to a workspace alongside its primary root.
 *
 * <p>Attached folders default to read-only reference ({@code writable = false}) so an agent
 * can inspect sibling repositories without accidentally modifying them, while allowing users
 * to opt in to write access per folder.</p>
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class WorkspaceFolder {

    private String path;

    private String alias;

    @Builder.Default
    private boolean writable = false;

    public Path resolvePath() {
        if (path == null || path.trim().isEmpty()) {
            return null;
        }
        return Paths.get(path.trim()).toAbsolutePath().normalize();
    }

    public String displayName() {
        if (alias != null && !alias.trim().isEmpty()) {
            return alias.trim();
        }
        Path resolved = resolvePath();
        if (resolved == null) {
            return "";
        }
        Path fileName = resolved.getFileName();
        return fileName == null ? resolved.toString() : fileName.toString();
    }
}
