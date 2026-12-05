package io.github.lnyocly.ai4j.harness;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Result of a Phase 1 soft archive and/or Phase 2 verified physical purge operation.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ColdArchiveResult {

    private String tenantId;
    private String harnessId;
    private boolean dryRun;
    private boolean purged;
    private long archivedBeforeEpochMs;

    private String manifestSha256;
    private String manifestStorageKey;
    private String bundleSha256;
    private String bundleStorageKey;
    private long bundleSizeBytes;

    private int archivedEntities;
    private int archivedEvents;
    private int archivedRelations;

    private int purgedEntities;
    private int purgedEvents;
    private int purgedRelations;

    private long executedAtEpochMs;

    @Builder.Default
    private List<String> purgedManifestSha256s = new ArrayList<String>();

    @Builder.Default
    private List<ArchiveManifest.ArchivedEntityRef> entities = new ArrayList<ArchiveManifest.ArchivedEntityRef>();
}
