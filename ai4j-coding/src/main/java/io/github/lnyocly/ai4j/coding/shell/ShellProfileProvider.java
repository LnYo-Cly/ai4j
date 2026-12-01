package io.github.lnyocly.ai4j.coding.shell;

import java.util.List;
import java.util.Optional;

/**
 * Discovers and resolves local shell profiles for the current machine.
 */
public interface ShellProfileProvider {

    /**
     * Lists all detected shell profiles in priority order.
     */
    List<ShellProfile> listProfiles();

    /**
     * Looks up a specific profile by id (for example {@code git-bash}, {@code pwsh},
     * {@code powershell}, {@code cmd}, {@code wsl:<distro>}, {@code posix}).
     */
    Optional<ShellProfile> findProfile(String profileId);

    /**
     * Resolves the requested profile id, or auto-detects the preferred shell when
     * {@code preferredProfileId} is {@code null}, blank, {@code "auto"}, or unavailable.
     */
    ShellProfile resolveProfile(String preferredProfileId);

    default ShellProfile defaultProfile() {
        return resolveProfile("auto");
    }
}
