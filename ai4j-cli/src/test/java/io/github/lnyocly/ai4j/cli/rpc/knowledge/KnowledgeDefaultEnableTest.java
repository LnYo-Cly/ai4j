package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.cli.rpc.DocumentParserService;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Path;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class KnowledgeDefaultEnableTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void shouldAutoEnableAvailableDatasetsWhenSettingEnabledAndStayIdleWhenEmptyOrDisabled() throws Exception {
        Path ws = temporaryFolder.newFolder("kb-ws").toPath();
        Path kbRoot = temporaryFolder.newFolder("kb-root").toPath();
        KnowledgeStorageContext storage = new KnowledgeStorageContext(kbRoot, ws);
        KnowledgeBaseService kb = new KnowledgeBaseService(storage, new DocumentParserService(ws), Collections.<String, String>emptyMap());
        try {
            KnowledgeSessionBinder binder = new KnowledgeSessionBinder(kb);

            final AtomicBoolean enabled = new AtomicBoolean(true);
            binder.setDefaultKnowledgePolicySuppliers(
                    () -> Boolean.valueOf(enabled.get()),
                    () -> KnowledgeDatasetModels.SessionRetrievalMode.TOOL_AUTO
            );

            // No datasets yet -> zero overhead, inactive
            assertTrue(binder.getMount("sess-1").mountedDatasetIds.isEmpty());
            assertFalse(binder.isToolAutoActive("sess-1"));

            // Create a dataset -> automatically available in new sessions with TOOL_AUTO
            KnowledgeBaseService.CreateDatasetRequest req = new KnowledgeBaseService.CreateDatasetRequest();
            req.name = "Architecture Docs";
            req.description = "desc";
            req.scope = KnowledgeDatasetModels.DatasetScope.PERSONAL;
            KnowledgeDatasetModels.DatasetView ds = kb.createDataset(req);

            KnowledgeDatasetModels.SessionMountConfig autoMount = binder.getMount("sess-1");
            assertEquals(1, autoMount.mountedDatasetIds.size());
            assertEquals(ds.id, autoMount.mountedDatasetIds.get(0));
            assertEquals(KnowledgeDatasetModels.SessionRetrievalMode.TOOL_AUTO, autoMount.retrievalMode);
            assertTrue(binder.isToolAutoActive("sess-1"));

            // Disable globally in Settings -> immediately stops mounting
            enabled.set(false);
            assertTrue(binder.getMount("sess-1").mountedDatasetIds.isEmpty());
            assertFalse(binder.isToolAutoActive("sess-1"));
        } finally {
            kb.close();
        }
    }
}
