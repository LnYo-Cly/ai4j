package io.github.lnyocly.ai4j.plugin.auth.directory;

import io.github.lnyocly.ai4j.harness.auth.DepartmentInfo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reconstructs canonical hierarchical department paths (e.g. {@code /root/eng/backend})
 * from parent-child department references while guarding against cyclic graphs.
 */
final class DepartmentPathBuilder {

    private DepartmentPathBuilder() {
    }

    static List<DepartmentInfo> buildPaths(List<DepartmentInfo> departments) {
        if (departments == null || departments.isEmpty()) {
            return Collections.emptyList();
        }
        Map<String, DepartmentInfo> byId = new LinkedHashMap<String, DepartmentInfo>();
        for (DepartmentInfo dept : departments) {
            if (dept != null) {
                byId.put(dept.getDepartmentId(), dept);
            }
        }
        Map<String, String> resolvedPaths = new LinkedHashMap<String, String>();
        List<DepartmentInfo> result = new ArrayList<DepartmentInfo>(byId.size());
        for (DepartmentInfo dept : byId.values()) {
            String path = resolvePath(dept.getDepartmentId(), byId, resolvedPaths, new HashSet<String>());
            result.add(DepartmentInfo.builder()
                    .tenantId(dept.getTenantId())
                    .departmentId(dept.getDepartmentId())
                    .name(dept.getName())
                    .parentDepartmentId(dept.getParentDepartmentId())
                    .path(path)
                    .attributes(dept.getAttributes())
                    .build());
        }
        return Collections.unmodifiableList(result);
    }

    static Map<String, String> pathIndex(List<DepartmentInfo> departments) {
        Map<String, String> index = new LinkedHashMap<String, String>();
        if (departments != null) {
            for (DepartmentInfo dept : departments) {
                if (dept != null) {
                    index.put(dept.getDepartmentId(), dept.getPath());
                }
            }
        }
        return index;
    }

    private static String resolvePath(String deptId,
                                      Map<String, DepartmentInfo> byId,
                                      Map<String, String> cache,
                                      Set<String> visiting) {
        String existing = cache.get(deptId);
        if (existing != null) {
            return existing;
        }
        DepartmentInfo dept = byId.get(deptId);
        if (dept == null) {
            return "/" + deptId;
        }
        String parentId = dept.getParentDepartmentId();
        String path;
        if (parentId == null || parentId.equals(deptId) || !byId.containsKey(parentId) || !visiting.add(deptId)) {
            path = "/" + deptId;
        } else {
            String parentPath = resolvePath(parentId, byId, cache, visiting);
            visiting.remove(deptId);
            path = parentPath + "/" + deptId;
        }
        cache.put(deptId, path);
        return path;
    }
}
