package io.github.lnyocly.ai4j.harness.auth;

import java.util.List;
import java.util.Optional;

/**
 * Pure Java 8 SPI for resolving tenant members and organizational departments.
 */
public interface DirectoryResolver {

    /** Stable identifier of this directory resolver. */
    String resolverId();

    /** Looks up a principal within a single tenant. Must never cross tenant boundaries. */
    Optional<AuthPrincipal> findPrincipal(String tenantId, String principalId);

    /** Looks up a department within a single tenant. */
    Optional<DepartmentInfo> findDepartment(String tenantId, String departmentId);

    /** Lists departments belonging to {@code tenantId}. */
    List<DepartmentInfo> listDepartments(String tenantId);

    /** Lists principals belonging to {@code departmentId} within {@code tenantId}. */
    List<AuthPrincipal> listDepartmentMembers(String tenantId, String departmentId);
}
