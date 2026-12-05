package io.github.lnyocly.ai4j.harness.hub;

import io.github.lnyocly.ai4j.harness.CursorPage;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TaskStatus;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.WorkRecord;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Strictly sanitized read-only board query service for Scenario 4 public visibility.
 *
 * <p>Operates strictly inside a controlled {@link TenantContext} pinned to the single
 * configured {@code ai4j.harness.hub.public-board.tenant-id}. Exposes ONLY non-sensitive
 * work/task progress fields and aggregate counts; never leaks PII, credentials,
 * PeerInbox messages, escalations, metadata, or fleet node secrets.</p>
 */
@Service
public class HarnessPublicBoardService {

    private static final int PAGE_SIZE = 200;
    private static final int MIN_ITEMS = 1;
    private static final int MAX_ITEMS_CEILING = 1000;

    private final HarnessCommandGateway gateway;
    private final HarnessHubProperties properties;

    public HarnessPublicBoardService(HarnessCommandGateway gateway, HarnessHubProperties properties) {
        if (gateway == null) {
            throw new IllegalArgumentException("HarnessCommandGateway is required");
        }
        this.gateway = gateway;
        this.properties = properties == null ? new HarnessHubProperties() : properties;
    }

    public boolean isEnabled() {
        return properties.getPublicBoard() != null && properties.getPublicBoard().isEnabled();
    }

    public Map<String, Object> buildBoardSnapshot() {
        HarnessHubProperties.PublicBoard cfg = properties.getPublicBoard() == null
                ? new HarnessHubProperties.PublicBoard() : properties.getPublicBoard();
        final String tenantId = TenantContext.normalizeTenantId(
                trimOrDefault(cfg.getTenantId(), TenantContext.DEFAULT_TENANT_ID));
        final String title = trimOrDefault(cfg.getTitle(), "AI4J Harness Public Board");
        final int maxItems = clampMaxItems(cfg.getMaxItems());

        List<WorkRecord> allWorks;
        List<TaskRecord> allTasks;
        try (TenantContext.Scope ignored = TenantContext.open(tenantId)) {
            allWorks = fetchAllWorks();
            allTasks = fetchAllTasks();
        }

        Collections.sort(allWorks, WORK_ORDER);
        Collections.sort(allTasks, TASK_ORDER);

        int activeTasks = 0;
        int inReviewTasks = 0;
        int doneTasks = 0;
        for (TaskRecord task : allTasks) {
            if (task == null || task.getStatus() == null) {
                continue;
            }
            if (task.getStatus() == TaskStatus.ACTIVE) {
                activeTasks++;
            } else if (task.getStatus() == TaskStatus.IN_REVIEW) {
                inReviewTasks++;
            } else if (task.getStatus() == TaskStatus.DONE) {
                doneTasks++;
            }
        }

        List<Map<String, Object>> sanitizedWorks = new ArrayList<Map<String, Object>>(Math.min(allWorks.size(), maxItems));
        for (int i = 0; i < allWorks.size() && sanitizedWorks.size() < maxItems; i++) {
            WorkRecord work = allWorks.get(i);
            if (work == null) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("id", work.getWorkId());
            item.put("title", work.getTitle());
            item.put("status", work.getStatus() == null ? null : work.getStatus().name());
            item.put("updatedAtEpochMs", Long.valueOf(work.getUpdatedAtEpochMs()));
            sanitizedWorks.add(item);
        }

        List<Map<String, Object>> sanitizedTasks = new ArrayList<Map<String, Object>>(Math.min(allTasks.size(), maxItems));
        for (int i = 0; i < allTasks.size() && sanitizedTasks.size() < maxItems; i++) {
            TaskRecord task = allTasks.get(i);
            if (task == null) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("id", task.getTaskId());
            item.put("workId", task.getWorkId());
            item.put("title", task.getTitle());
            item.put("status", task.getStatus() == null ? null : task.getStatus().name());
            item.put("priority", Integer.valueOf(task.getPriority()));
            item.put("updatedAtEpochMs", Long.valueOf(task.getUpdatedAtEpochMs()));
            sanitizedTasks.add(item);
        }

        Map<String, Object> summary = new LinkedHashMap<String, Object>();
        summary.put("totalWorks", Integer.valueOf(allWorks.size()));
        summary.put("activeTasks", Integer.valueOf(activeTasks));
        summary.put("inReviewTasks", Integer.valueOf(inReviewTasks));
        summary.put("doneTasks", Integer.valueOf(doneTasks));

        Map<String, Object> response = new LinkedHashMap<String, Object>();
        response.put("enabled", Boolean.TRUE);
        response.put("title", title);
        response.put("tenantId", tenantId);
        response.put("generatedAtEpochMs", Long.valueOf(System.currentTimeMillis()));
        response.put("summary", summary);
        response.put("works", sanitizedWorks);
        response.put("tasks", sanitizedTasks);
        return response;
    }

    private List<WorkRecord> fetchAllWorks() {
        List<WorkRecord> all = new ArrayList<WorkRecord>();
        String cursor = null;
        while (true) {
            CursorPage<WorkRecord> page = gateway.listWorksPage(null, null, cursor, PAGE_SIZE);
            if (page == null || page.getItems() == null || page.getItems().isEmpty()) {
                break;
            }
            all.addAll(page.getItems());
            if (!page.isHasMore() || page.getNextCursor() == null || page.getNextCursor().equals(cursor)) {
                break;
            }
            cursor = page.getNextCursor();
        }
        return all;
    }

    private List<TaskRecord> fetchAllTasks() {
        List<TaskRecord> all = new ArrayList<TaskRecord>();
        String cursor = null;
        while (true) {
            CursorPage<TaskRecord> page = gateway.listTasksPage(null, null, cursor, PAGE_SIZE);
            if (page == null || page.getItems() == null || page.getItems().isEmpty()) {
                break;
            }
            all.addAll(page.getItems());
            if (!page.isHasMore() || page.getNextCursor() == null || page.getNextCursor().equals(cursor)) {
                break;
            }
            cursor = page.getNextCursor();
        }
        return all;
    }

    private static int clampMaxItems(int raw) {
        if (raw < MIN_ITEMS) {
            return MIN_ITEMS;
        }
        return Math.min(raw, MAX_ITEMS_CEILING);
    }

    private static String trimOrDefault(String value, String fallback) {
        if (value == null || value.trim().isEmpty()) {
            return fallback;
        }
        return value.trim();
    }

    private static final Comparator<WorkRecord> WORK_ORDER = new Comparator<WorkRecord>() {
        @Override
        public int compare(WorkRecord a, WorkRecord b) {
            int cmp = Long.compare(b.getUpdatedAtEpochMs(), a.getUpdatedAtEpochMs());
            if (cmp != 0) {
                return cmp;
            }
            return safeString(a.getWorkId()).compareTo(safeString(b.getWorkId()));
        }
    };

    private static final Comparator<TaskRecord> TASK_ORDER = new Comparator<TaskRecord>() {
        @Override
        public int compare(TaskRecord a, TaskRecord b) {
            int cmp = Long.compare(b.getUpdatedAtEpochMs(), a.getUpdatedAtEpochMs());
            if (cmp != 0) {
                return cmp;
            }
            return safeString(a.getTaskId()).compareTo(safeString(b.getTaskId()));
        }
    };

    private static String safeString(String value) {
        return value == null ? "" : value;
    }
}
