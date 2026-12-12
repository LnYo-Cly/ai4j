package io.github.lnyocly.ai4j.harness.auth;

import io.github.lnyocly.ai4j.harness.HarnessJson;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Project binding specification returned by {@code GET /api/harness/projects/{projectId}/binding-spec}.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ProjectBindingSpec {

    private String centerId;
    private String tenantId;
    private String projectId;
    @Builder.Default
    private List<String> allowedRepoRemotes = new ArrayList<String>();
    private String repoFingerprint;
    private ProjectMemberStatus memberStatus;
    private ProjectMemberRole memberRole;
    private boolean approvalRequired;
    private boolean deviceBound;
    @Builder.Default
    private List<String> boundDeviceIds = new ArrayList<String>();
    @Builder.Default
    private boolean privateSessionsIsolated = true;
    private long updatedAtEpochMs;

    public ProjectBindingSpec copy() {
        ProjectBindingSpec copied = HarnessJson.copy(this, ProjectBindingSpec.class);
        if (copied != null) {
            if (copied.getAllowedRepoRemotes() == null) {
                copied.setAllowedRepoRemotes(new ArrayList<String>());
            }
            if (copied.getBoundDeviceIds() == null) {
                copied.setBoundDeviceIds(new ArrayList<String>());
            }
        }
        return copied;
    }
}
