package io.github.lnyocly.ai4j.cli.session;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.coding.session.CodingSessionDescriptor;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

public class FileCodingSessionStore implements CodingSessionStore {

    static final int MAX_SUMMARY_CACHE_ENTRIES = 1024;

    private final Path directory;
    private final ConcurrentHashMap<Path, CachedSummaryEntry> summaryCache =
            new ConcurrentHashMap<Path, CachedSummaryEntry>();
    private final AtomicLong listParseCount = new AtomicLong(0L);

    public FileCodingSessionStore(Path directory) {
        this.directory = directory;
    }

    @Override
    public StoredCodingSession save(StoredCodingSession session) throws IOException {
        if (session == null || isBlank(session.getSessionId())) {
            throw new IllegalArgumentException("sessionId is required");
        }

        Files.createDirectories(directory);
        Path file = resolveFile(session.getSessionId());
        long now = System.currentTimeMillis();
        StoredCodingSession existing = Files.exists(file) ? load(session.getSessionId()) : null;

        StoredCodingSession toPersist = session.toBuilder()
                .createdAtEpochMs(existing == null || existing.getCreatedAtEpochMs() <= 0 ? now : existing.getCreatedAtEpochMs())
                .updatedAtEpochMs(now)
                .rootSessionId(firstNonBlank(
                        session.getRootSessionId(),
                        existing == null ? null : existing.getRootSessionId(),
                        session.getSessionId()
                ))
                .parentSessionId(firstNonBlank(
                        session.getParentSessionId(),
                        existing == null ? null : existing.getParentSessionId()
                ))
                .storePath(file.toAbsolutePath().normalize().toString())
                .build();

        Files.write(file, CliJson.toPrettyJsonBytes(toPersist));
        try {
            Path key = file.toAbsolutePath().normalize();
            BasicFileAttributes attrs = Files.readAttributes(file, BasicFileAttributes.class);
            StoredCodingSession summaryOnly = stripState(toPersist);
            putCachedSummary(key, new CachedSummaryEntry(
                    attrs.lastModifiedTime().toMillis(),
                    attrs.size(),
                    summaryOnly,
                    toDescriptor(summaryOnly)
            ));
        } catch (IOException ignored) {
            // Next list() will refresh from disk.
        }
        return toPersist;
    }

    @Override
    public StoredCodingSession load(String sessionId) throws IOException {
        if (isBlank(sessionId)) {
            throw new IllegalArgumentException("sessionId is required");
        }
        Path file = resolveFile(sessionId);
        if (!Files.exists(file)) {
            return null;
        }
        StoredCodingSession session = CliJson.fromJson(
                Files.readAllBytes(file),
                StoredCodingSession.class
        );
        if (session == null) {
            return null;
        }
        return normalize(session, file);
    }

    @Override
    public List<StoredCodingSession> list() throws IOException {
        List<CachedSummaryEntry> entries = loadCachedEntries();
        if (entries.isEmpty()) {
            return Collections.emptyList();
        }
        List<StoredCodingSession> sessions = new ArrayList<StoredCodingSession>(entries.size());
        for (CachedSummaryEntry entry : entries) {
            sessions.add(entry.summarySession.toBuilder().build());
        }
        Collections.sort(sessions, Comparator.comparingLong(StoredCodingSession::getUpdatedAtEpochMs).reversed());
        return sessions;
    }

    @Override
    public List<CodingSessionDescriptor> listDescriptors() throws IOException {
        List<CachedSummaryEntry> entries = loadCachedEntries();
        if (entries.isEmpty()) {
            return Collections.emptyList();
        }
        List<CodingSessionDescriptor> descriptors = new ArrayList<CodingSessionDescriptor>(entries.size());
        for (CachedSummaryEntry entry : entries) {
            descriptors.add(entry.descriptor.toBuilder().build());
        }
        Collections.sort(descriptors, Comparator.comparingLong(CodingSessionDescriptor::getUpdatedAtEpochMs).reversed());
        return descriptors;
    }

    @Override
    public Path getDirectory() {
        return directory;
    }

    long getListParseCount() {
        return listParseCount.get();
    }

    int getSummaryCacheSize() {
        return summaryCache.size();
    }

    private List<CachedSummaryEntry> loadCachedEntries() throws IOException {
        if (!Files.exists(directory)) {
            summaryCache.clear();
            return Collections.emptyList();
        }
        List<CachedSummaryEntry> result = new ArrayList<CachedSummaryEntry>();
        Set<Path> seenPaths = new HashSet<Path>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory, "*.json")) {
            for (Path file : stream) {
                Path normalizedKey = file.toAbsolutePath().normalize();
                BasicFileAttributes attrs;
                try {
                    attrs = Files.readAttributes(file, BasicFileAttributes.class);
                } catch (NoSuchFileException gone) {
                    summaryCache.remove(normalizedKey);
                    continue;
                }
                if (!attrs.isRegularFile()) {
                    continue;
                }
                seenPaths.add(normalizedKey);
                long mtime = attrs.lastModifiedTime().toMillis();
                long size = attrs.size();
                CachedSummaryEntry cached = summaryCache.get(normalizedKey);
                if (cached != null && cached.lastModifiedMillis == mtime && cached.fileSize == size) {
                    result.add(cached);
                    continue;
                }
                SessionSummaryRecord header;
                try {
                    header = CliJson.fromJson(Files.readAllBytes(file), SessionSummaryRecord.class);
                } catch (NoSuchFileException gone) {
                    summaryCache.remove(normalizedKey);
                    continue;
                }
                listParseCount.incrementAndGet();
                if (header != null) {
                    StoredCodingSession summarySession = normalize(header.toSummarySession(), file);
                    CachedSummaryEntry entry = new CachedSummaryEntry(
                            mtime,
                            size,
                            summarySession,
                            toDescriptor(summarySession)
                    );
                    putCachedSummary(normalizedKey, entry);
                    result.add(entry);
                }
            }
        }
        if (!summaryCache.isEmpty()) {
            summaryCache.keySet().retainAll(seenPaths);
        }
        return result;
    }

    private void putCachedSummary(Path key, CachedSummaryEntry entry) {
        if (summaryCache.size() >= MAX_SUMMARY_CACHE_ENTRIES && !summaryCache.containsKey(key)) {
            Iterator<Path> it = summaryCache.keySet().iterator();
            int toRemove = Math.max(1, MAX_SUMMARY_CACHE_ENTRIES / 8);
            while (it.hasNext() && toRemove > 0) {
                it.next();
                it.remove();
                toRemove--;
            }
        }
        summaryCache.put(key, entry);
    }

    private Path resolveFile(String sessionId) {
        return directory.resolve(sanitizeSessionId(sessionId) + ".json");
    }

    private String sanitizeSessionId(String sessionId) {
        return sessionId.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    private StoredCodingSession normalize(StoredCodingSession session, Path file) {
        session.setStorePath(file.toAbsolutePath().normalize().toString());
        if (isBlank(session.getRootSessionId())) {
            session.setRootSessionId(session.getSessionId());
        }
        return session;
    }

    private StoredCodingSession stripState(StoredCodingSession session) {
        return session.toBuilder().state(null).build();
    }

    private CodingSessionDescriptor toDescriptor(StoredCodingSession session) {
        String rootId = isBlank(session.getRootSessionId()) ? session.getSessionId() : session.getRootSessionId();
        return CodingSessionDescriptor.builder()
                .sessionId(session.getSessionId())
                .rootSessionId(rootId)
                .parentSessionId(session.getParentSessionId())
                .provider(session.getProvider())
                .protocol(session.getProtocol())
                .model(session.getModel())
                .workspace(session.getWorkspace())
                .summary(session.getSummary())
                .memoryItemCount(session.getMemoryItemCount())
                .processCount(session.getProcessCount())
                .activeProcessCount(session.getActiveProcessCount())
                .restoredProcessCount(session.getRestoredProcessCount())
                .createdAtEpochMs(session.getCreatedAtEpochMs())
                .updatedAtEpochMs(session.getUpdatedAtEpochMs())
                .build();
    }

    private String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (!isBlank(value)) {
                return value;
            }
        }
        return null;
    }

    private boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static final class CachedSummaryEntry {
        final long lastModifiedMillis;
        final long fileSize;
        final StoredCodingSession summarySession;
        final CodingSessionDescriptor descriptor;

        CachedSummaryEntry(long lastModifiedMillis,
                           long fileSize,
                           StoredCodingSession summarySession,
                           CodingSessionDescriptor descriptor) {
            this.lastModifiedMillis = lastModifiedMillis;
            this.fileSize = fileSize;
            this.summarySession = summarySession;
            this.descriptor = descriptor;
        }
    }

    /**
     * Lightweight summary projection for {@code list()} / {@code listDescriptors()} that
     * intentionally omits {@code state} so Jackson skips multi-MB memory snapshots on cache misses.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    static final class SessionSummaryRecord {
        private String sessionId;
        private String rootSessionId;
        private String parentSessionId;
        private String provider;
        private String protocol;
        private String model;
        private String workspace;
        private String workspaceDescription;
        private String systemPrompt;
        private String instructions;
        private String summary;
        private int memoryItemCount;
        private int processCount;
        private int activeProcessCount;
        private int restoredProcessCount;
        private long createdAtEpochMs;
        private long updatedAtEpochMs;
        private String storePath;

        public String getSessionId() { return sessionId; }
        public void setSessionId(String sessionId) { this.sessionId = sessionId; }
        public String getRootSessionId() { return rootSessionId; }
        public void setRootSessionId(String rootSessionId) { this.rootSessionId = rootSessionId; }
        public String getParentSessionId() { return parentSessionId; }
        public void setParentSessionId(String parentSessionId) { this.parentSessionId = parentSessionId; }
        public String getProvider() { return provider; }
        public void setProvider(String provider) { this.provider = provider; }
        public String getProtocol() { return protocol; }
        public void setProtocol(String protocol) { this.protocol = protocol; }
        public String getModel() { return model; }
        public void setModel(String model) { this.model = model; }
        public String getWorkspace() { return workspace; }
        public void setWorkspace(String workspace) { this.workspace = workspace; }
        public String getWorkspaceDescription() { return workspaceDescription; }
        public void setWorkspaceDescription(String workspaceDescription) { this.workspaceDescription = workspaceDescription; }
        public String getSystemPrompt() { return systemPrompt; }
        public void setSystemPrompt(String systemPrompt) { this.systemPrompt = systemPrompt; }
        public String getInstructions() { return instructions; }
        public void setInstructions(String instructions) { this.instructions = instructions; }
        public String getSummary() { return summary; }
        public void setSummary(String summary) { this.summary = summary; }
        public int getMemoryItemCount() { return memoryItemCount; }
        public void setMemoryItemCount(int memoryItemCount) { this.memoryItemCount = memoryItemCount; }
        public int getProcessCount() { return processCount; }
        public void setProcessCount(int processCount) { this.processCount = processCount; }
        public int getActiveProcessCount() { return activeProcessCount; }
        public void setActiveProcessCount(int activeProcessCount) { this.activeProcessCount = activeProcessCount; }
        public int getRestoredProcessCount() { return restoredProcessCount; }
        public void setRestoredProcessCount(int restoredProcessCount) { this.restoredProcessCount = restoredProcessCount; }
        public long getCreatedAtEpochMs() { return createdAtEpochMs; }
        public void setCreatedAtEpochMs(long createdAtEpochMs) { this.createdAtEpochMs = createdAtEpochMs; }
        public long getUpdatedAtEpochMs() { return updatedAtEpochMs; }
        public void setUpdatedAtEpochMs(long updatedAtEpochMs) { this.updatedAtEpochMs = updatedAtEpochMs; }
        public String getStorePath() { return storePath; }
        public void setStorePath(String storePath) { this.storePath = storePath; }

        StoredCodingSession toSummarySession() {
            return StoredCodingSession.builder()
                    .sessionId(sessionId)
                    .rootSessionId(rootSessionId)
                    .parentSessionId(parentSessionId)
                    .provider(provider)
                    .protocol(protocol)
                    .model(model)
                    .workspace(workspace)
                    .workspaceDescription(workspaceDescription)
                    .systemPrompt(systemPrompt)
                    .instructions(instructions)
                    .summary(summary)
                    .memoryItemCount(memoryItemCount)
                    .processCount(processCount)
                    .activeProcessCount(activeProcessCount)
                    .restoredProcessCount(restoredProcessCount)
                    .createdAtEpochMs(createdAtEpochMs)
                    .updatedAtEpochMs(updatedAtEpochMs)
                    .storePath(storePath)
                    .state(null)
                    .build();
        }
    }
}

