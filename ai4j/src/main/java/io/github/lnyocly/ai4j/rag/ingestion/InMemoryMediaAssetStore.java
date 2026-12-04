package io.github.lnyocly.ai4j.rag.ingestion;

import io.github.lnyocly.ai4j.rag.RagMediaRef;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Thread-safe in-memory {@link MediaAssetStore} with configurable URL prefix
 * (default {@code "/api/rag/assets/"}) for safe frontend asset resolution.
 */
public class InMemoryMediaAssetStore implements MediaAssetStore {

    public static final String DEFAULT_URL_PREFIX = "/api/rag/assets/";

    private final String urlPrefix;
    private final ConcurrentHashMap<String, MediaAsset> assetsById =
            new ConcurrentHashMap<String, MediaAsset>();
    private final ConcurrentHashMap<String, CopyOnWriteArrayList<String>> assetIdsByDocument =
            new ConcurrentHashMap<String, CopyOnWriteArrayList<String>>();

    public InMemoryMediaAssetStore() {
        this(DEFAULT_URL_PREFIX);
    }

    public InMemoryMediaAssetStore(String urlPrefix) {
        this.urlPrefix = normalizeUrlPrefix(urlPrefix);
    }

    @Override
    public RagMediaRef save(MediaAsset asset) {
        if (asset == null) {
            throw new IllegalArgumentException("asset is required");
        }
        String assetId = isBlank(asset.getAssetId())
                ? UUID.randomUUID().toString()
                : asset.getAssetId().trim();
        MediaAsset copy = copyAsset(asset, assetId);
        assetsById.put(assetId, copy);
        if (!isBlank(copy.getDocumentId())) {
            String docKey = copy.getDocumentId().trim();
            CopyOnWriteArrayList<String> list = assetIdsByDocument.get(docKey);
            if (list == null) {
                CopyOnWriteArrayList<String> created = new CopyOnWriteArrayList<String>();
                CopyOnWriteArrayList<String> raced = assetIdsByDocument.putIfAbsent(docKey, created);
                list = raced != null ? raced : created;
            }
            list.addIfAbsent(assetId);
        }
        return toMediaRef(copy);
    }

    @Override
    public MediaAsset load(String assetId) {
        if (isBlank(assetId)) {
            return null;
        }
        MediaAsset stored = assetsById.get(assetId.trim());
        return stored == null ? null : copyAsset(stored, stored.getAssetId());
    }

    @Override
    public List<RagMediaRef> listByDocument(String documentId) {
        return listByDocument(null, documentId);
    }

    @Override
    public List<RagMediaRef> listByDocument(String dataset, String documentId) {
        if (isBlank(documentId)) {
            return Collections.emptyList();
        }
        String targetDataset = isBlank(dataset) ? null : dataset.trim();
        CopyOnWriteArrayList<String> ids = assetIdsByDocument.get(documentId.trim());
        if (ids == null || ids.isEmpty()) {
            return Collections.emptyList();
        }
        List<RagMediaRef> refs = new ArrayList<RagMediaRef>(ids.size());
        for (String id : ids) {
            MediaAsset asset = assetsById.get(id);
            if (asset != null && matchesDataset(asset, targetDataset)) {
                refs.add(toMediaRef(asset));
            }
        }
        return refs;
    }

    @Override
    public boolean deleteByDocument(String documentId) {
        return deleteByDocument(null, documentId);
    }

    @Override
    public boolean deleteByDocument(String dataset, String documentId) {
        if (isBlank(documentId)) {
            return false;
        }
        String docKey = documentId.trim();
        String targetDataset = isBlank(dataset) ? null : dataset.trim();
        if (targetDataset == null) {
            CopyOnWriteArrayList<String> ids = assetIdsByDocument.remove(docKey);
            if (ids == null || ids.isEmpty()) {
                return false;
            }
            boolean removed = false;
            for (String id : ids) {
                if (assetsById.remove(id) != null) {
                    removed = true;
                }
            }
            return removed;
        }
        CopyOnWriteArrayList<String> ids = assetIdsByDocument.get(docKey);
        if (ids == null || ids.isEmpty()) {
            return false;
        }
        boolean removed = false;
        for (String id : new ArrayList<String>(ids)) {
            MediaAsset asset = assetsById.get(id);
            if (asset != null && matchesDataset(asset, targetDataset)) {
                if (assetsById.remove(id, asset)) {
                    ids.remove(id);
                    removed = true;
                }
            }
        }
        if (ids.isEmpty()) {
            assetIdsByDocument.remove(docKey, ids);
        }
        return removed;
    }

    @Override
    public boolean deleteByIds(List<String> assetIds) {
        if (assetIds == null || assetIds.isEmpty()) {
            return false;
        }
        boolean removed = false;
        for (String rawId : assetIds) {
            if (isBlank(rawId)) {
                continue;
            }
            String id = rawId.trim();
            MediaAsset asset = assetsById.remove(id);
            if (asset != null) {
                removed = true;
                if (!isBlank(asset.getDocumentId())) {
                    String docKey = asset.getDocumentId().trim();
                    CopyOnWriteArrayList<String> ids = assetIdsByDocument.get(docKey);
                    if (ids != null) {
                        ids.remove(id);
                        if (ids.isEmpty()) {
                            assetIdsByDocument.remove(docKey, ids);
                        }
                    }
                }
            }
        }
        return removed;
    }

    private static boolean matchesDataset(MediaAsset asset, String targetDataset) {
        if (targetDataset == null) {
            return true;
        }
        String actual = isBlank(asset.getDataset()) ? null : asset.getDataset().trim();
        return actual == null || targetDataset.equals(actual);
    }

    @Override
    public String resolveUrl(String assetId) {
        if (isBlank(assetId)) {
            return null;
        }
        return urlPrefix + encodeUrlSegment(assetId.trim());
    }

    public String getUrlPrefix() {
        return urlPrefix;
    }

    private RagMediaRef toMediaRef(MediaAsset asset) {
        return RagMediaRef.builder()
                .assetId(asset.getAssetId())
                .kind(isBlank(asset.getKind()) ? "image" : asset.getKind())
                .url(resolveUrl(asset.getAssetId()))
                .mimeType(asset.getMimeType())
                .caption(asset.getCaption())
                .visualDescription(asset.getVisualDescription())
                .pageNumber(asset.getPageNumber())
                .bbox(asset.getBbox())
                .build();
    }

    static MediaAsset copyAsset(MediaAsset source, String assetId) {
        byte[] bytes = source.getBytes();
        return source.toBuilder()
                .assetId(assetId)
                .kind(isBlank(source.getKind()) ? "image" : source.getKind())
                .bytes(bytes == null ? null : Arrays.copyOf(bytes, bytes.length))
                .build();
    }

    static String normalizeUrlPrefix(String prefix) {
        if (isBlank(prefix)) {
            return DEFAULT_URL_PREFIX;
        }
        String trimmed = prefix.trim();
        return trimmed.endsWith("/") ? trimmed : trimmed + "/";
    }

    static String encodeUrlSegment(String segment) {
        try {
            return URLEncoder.encode(segment, StandardCharsets.UTF_8.name()).replace("+", "%20");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException("UTF-8 charset not available", e);
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
