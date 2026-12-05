package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import io.github.lnyocly.ai4j.agent.rag.InMemoryTabularDataSource;
import io.github.lnyocly.ai4j.agent.rag.KnowledgeGrepDataSource;
import io.github.lnyocly.ai4j.agent.rag.TabularDataSource;
import io.github.lnyocly.ai4j.rag.DocumentChunkStore;
import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.ingestion.LocalFileDocumentChunkStore;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * Package-private read-only data-source adapters backed by the knowledge datasets
 * currently mounted on a {@link KnowledgeSessionBinder} session.
 */
final class KnowledgeSessionMountedDataSources {

    private KnowledgeSessionMountedDataSources() {
    }

    static DocumentChunkStore chunkStore(KnowledgeSessionBinder binder,
                                         KnowledgeBaseService knowledgeService,
                                         Supplier<String> sessionIdSupplier) {
        return new MountedChunkStore(binder, knowledgeService, sessionIdSupplier);
    }

    static TabularDataSource tabularDataSource(KnowledgeSessionBinder binder,
                                               KnowledgeBaseService knowledgeService,
                                               Supplier<String> sessionIdSupplier) {
        return new MountedTabularDataSource(binder, knowledgeService, sessionIdSupplier);
    }

    static KnowledgeGrepDataSource grepDataSource(KnowledgeSessionBinder binder,
                                                  KnowledgeBaseService knowledgeService,
                                                  Supplier<String> sessionIdSupplier) {
        return new MountedGrepDataSource(binder, knowledgeService, sessionIdSupplier);
    }

    private static final class MountedChunkStore implements DocumentChunkStore {
        private final KnowledgeSessionBinder binder;
        private final KnowledgeBaseService knowledgeService;
        private final Supplier<String> sessionIdSupplier;

        private MountedChunkStore(KnowledgeSessionBinder binder,
                                  KnowledgeBaseService knowledgeService,
                                  Supplier<String> sessionIdSupplier) {
            this.binder = binder;
            this.knowledgeService = knowledgeService;
            this.sessionIdSupplier = sessionIdSupplier;
        }

        @Override
        public void save(String dataset, List<RagChunk> chunks) {
            // Read-only facade for agent tools.
        }

        @Override
        public RagChunk getById(String dataset, String chunkId) throws IOException {
            for (KnowledgeDatasetModels.DatasetRecord rec : mountedLocalRecords()) {
                RagChunk found = knowledgeService.getStorage().storesFor(rec.scope).chunkStore.getById(rec.id, chunkId);
                if (found != null) {
                    return found;
                }
            }
            return null;
        }

        @Override
        public List<RagChunk> getByIds(String dataset, List<String> chunkIds) throws IOException {
            List<RagChunk> out = new ArrayList<RagChunk>();
            for (KnowledgeDatasetModels.DatasetRecord rec : mountedLocalRecords()) {
                out.addAll(knowledgeService.getStorage().storesFor(rec.scope).chunkStore.getByIds(rec.id, chunkIds));
            }
            return out;
        }

        @Override
        public List<RagChunk> listByDocument(String dataset, String documentId) throws IOException {
            for (KnowledgeDatasetModels.DatasetRecord rec : mountedLocalRecords()) {
                List<RagChunk> list = knowledgeService.getStorage().storesFor(rec.scope).chunkStore.listByDocument(rec.id, documentId);
                if (list != null && !list.isEmpty()) {
                    return list;
                }
            }
            return Collections.emptyList();
        }

        @Override
        public List<RagChunk> listByDocumentAndPage(String dataset, String documentId, int pageNumber) throws IOException {
            for (KnowledgeDatasetModels.DatasetRecord rec : mountedLocalRecords()) {
                List<RagChunk> list = knowledgeService.getStorage().storesFor(rec.scope)
                        .chunkStore.listByDocumentAndPage(rec.id, documentId, pageNumber);
                if (list != null && !list.isEmpty()) {
                    return list;
                }
            }
            return Collections.emptyList();
        }

        @Override
        public List<RagChunk> listByDocumentAndSection(String dataset, String documentId, String sectionTitle) throws IOException {
            for (KnowledgeDatasetModels.DatasetRecord rec : mountedLocalRecords()) {
                List<RagChunk> list = knowledgeService.getStorage().storesFor(rec.scope)
                        .chunkStore.listByDocumentAndSection(rec.id, documentId, sectionTitle);
                if (list != null && !list.isEmpty()) {
                    return list;
                }
            }
            return Collections.emptyList();
        }

        @Override
        public boolean deleteByDocument(String dataset, String documentId) {
            return false;
        }

        private List<KnowledgeDatasetModels.DatasetRecord> mountedLocalRecords() {
            String sid = sessionIdSupplier == null ? KnowledgeSessionBinder.DEFAULT_SESSION_KEY : sessionIdSupplier.get();
            List<KnowledgeDatasetModels.DatasetRecord> out = new ArrayList<KnowledgeDatasetModels.DatasetRecord>();
            for (String id : binder.resolveEffectiveDatasetIds(sid, null)) {
                KnowledgeDatasetModels.DatasetRecord rec = knowledgeService.findDatasetRecord(id);
                if (rec != null && rec.scope != KnowledgeDatasetModels.DatasetScope.REMOTE) {
                    out.add(rec);
                }
            }
            return out;
        }
    }

    private static final class MountedTabularDataSource implements TabularDataSource {
        private final KnowledgeSessionBinder binder;
        private final KnowledgeBaseService knowledgeService;
        private final Supplier<String> sessionIdSupplier;

        private MountedTabularDataSource(KnowledgeSessionBinder binder,
                                         KnowledgeBaseService knowledgeService,
                                         Supplier<String> sessionIdSupplier) {
            this.binder = binder;
            this.knowledgeService = knowledgeService;
            this.sessionIdSupplier = sessionIdSupplier;
        }

        private InMemoryTabularDataSource materialize() {
            InMemoryTabularDataSource ds = new InMemoryTabularDataSource();
            String sid = sessionIdSupplier == null ? KnowledgeSessionBinder.DEFAULT_SESSION_KEY : sessionIdSupplier.get();
            List<String> ids = binder.resolveEffectiveDatasetIds(sid, null);
            if (ids.isEmpty()) {
                return ds;
            }
            for (LocalFileDocumentChunkStore.StoredDocument doc : knowledgeService.loadAllStoredDocuments(ids)) {
                if (doc == null || KnowledgeSessionBinder.isBlank(doc.getNormalizedContent())) {
                    continue;
                }
                String name = KnowledgeSessionBinder.firstNonBlank(doc.getSourceName(), doc.getDocumentId());
                String ext = DocumentParserLoaderAdapter.extractExtension(name).toLowerCase(Locale.ROOT);
                String tableName = name.replaceAll("[^A-Za-z0-9._-]", "_");
                if ("csv".equals(ext)) {
                    ds.registerCsv(tableName, doc.getNormalizedContent(), doc.getTitle());
                } else if ("tsv".equals(ext)) {
                    ds.registerTsv(tableName, doc.getNormalizedContent(), doc.getTitle());
                } else if (doc.getNormalizedContent().contains("|") && doc.getNormalizedContent().contains("---")) {
                    ds.registerMarkdownTable(tableName, doc.getNormalizedContent(), doc.getTitle());
                }
            }
            return ds;
        }

        @Override
        public List<String> listTables() {
            return materialize().listTables();
        }

        @Override
        public TableSchema getSchema(String tableName) {
            return materialize().getSchema(tableName);
        }

        @Override
        public TabularQueryResult query(TabularQuery query) {
            return materialize().query(query);
        }
    }

    private static final class MountedGrepDataSource implements KnowledgeGrepDataSource {
        private final KnowledgeSessionBinder binder;
        private final KnowledgeBaseService knowledgeService;
        private final Supplier<String> sessionIdSupplier;

        private MountedGrepDataSource(KnowledgeSessionBinder binder,
                                      KnowledgeBaseService knowledgeService,
                                      Supplier<String> sessionIdSupplier) {
            this.binder = binder;
            this.knowledgeService = knowledgeService;
            this.sessionIdSupplier = sessionIdSupplier;
        }

        @Override
        public List<KnowledgeDocumentText> listDocuments() {
            String sid = sessionIdSupplier == null ? KnowledgeSessionBinder.DEFAULT_SESSION_KEY : sessionIdSupplier.get();
            List<String> ids = binder.resolveEffectiveDatasetIds(sid, null);
            if (ids.isEmpty()) {
                return Collections.emptyList();
            }
            List<LocalFileDocumentChunkStore.StoredDocument> stored = knowledgeService.loadAllStoredDocuments(ids);
            if (stored == null || stored.isEmpty()) {
                return Collections.emptyList();
            }
            List<KnowledgeDocumentText> out = new ArrayList<KnowledgeDocumentText>(stored.size());
            for (LocalFileDocumentChunkStore.StoredDocument doc : stored) {
                if (doc == null || KnowledgeSessionBinder.isBlank(doc.getNormalizedContent())) {
                    continue;
                }
                out.add(KnowledgeDocumentText.builder()
                        .datasetId(doc.getDataset())
                        .documentId(doc.getDocumentId())
                        .sourceName(KnowledgeSessionBinder.firstNonBlank(doc.getSourceName(), doc.getTitle(), doc.getDocumentId()))
                        .title(doc.getTitle())
                        .content(doc.getNormalizedContent())
                        .metadata(doc.getMetadata())
                        .build());
            }
            return out;
        }
    }
}
