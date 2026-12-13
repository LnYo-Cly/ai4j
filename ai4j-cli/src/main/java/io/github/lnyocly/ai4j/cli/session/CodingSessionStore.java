package io.github.lnyocly.ai4j.cli.session;

import io.github.lnyocly.ai4j.coding.session.CodingSessionDescriptor;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public interface CodingSessionStore {

    StoredCodingSession save(StoredCodingSession session) throws IOException;

    StoredCodingSession load(String sessionId) throws IOException;

    List<StoredCodingSession> list() throws IOException;

    default List<CodingSessionDescriptor> listDescriptors() throws IOException {
        List<StoredCodingSession> sessions = list();
        List<CodingSessionDescriptor> descriptors = new ArrayList<CodingSessionDescriptor>(sessions.size());
        for (StoredCodingSession session : sessions) {
            if (session == null) {
                continue;
            }
            String rootId = (session.getRootSessionId() == null || session.getRootSessionId().trim().isEmpty())
                    ? session.getSessionId()
                    : session.getRootSessionId();
            descriptors.add(CodingSessionDescriptor.builder()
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
                    .build());
        }
        return descriptors;
    }

    Path getDirectory();
}

