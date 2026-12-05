package io.github.lnyocly.ai4j.coding.shell;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Describes a concrete local shell runtime available to the coding agent.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ShellProfile {

    public enum Kind {
        GIT_BASH,
        PWSH,
        POWERSHELL,
        CMD,
        WSL,
        POSIX
    }

    private String id;

    private String label;

    private String executablePath;

    private Kind kind;

    private String distroName;

    private String usageGuidance;

    public String resolveUsageGuidance() {
        if (usageGuidance != null && !usageGuidance.trim().isEmpty()) {
            return usageGuidance;
        }
        return ShellCommandSupport.buildShellUsageGuidance(this);
    }
}
