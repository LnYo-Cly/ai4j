package io.github.lnyocly.ai4j.vector.store;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Shared path-safety, deterministic key encoding, and Windows-safe atomic file I/O helpers
 * used by local file-backed RAG stores.
 */
public final class LocalFileStoreSupport {

    public static final String DEFAULT_DATASET_KEY = "_default";
    private static final int MAX_SLUG_LENGTH = 40;
    private static final int MOVE_RETRY_ATTEMPTS = 4;
    private static final long MOVE_RETRY_SLEEP_MS = 25L;

    private LocalFileStoreSupport() {
    }

    /**
     * Normalizes a dataset name (null/blank maps to {@code ""}) while rejecting path traversal
     * sequences, path separators, and control characters.
     */
    public static String normalizeDataset(String dataset) {
        if (dataset == null) {
            return "";
        }
        String trimmed = dataset.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        validateSafeIdentifier("dataset", trimmed);
        return trimmed;
    }

    /**
     * Validates an identifier ({@code dataset}, {@code documentId}, etc.).
     *
     * <p>Hierarchical {@code documentId} values containing relative {@code /} path separators
     * (for example {@code docs/guide/intro.md}) are permitted while strictly rejecting path
     * traversal ({@code ..}, {@code .} segments), leading/trailing/duplicate slashes, backslashes,
     * NUL/control characters, and Windows drive prefixes. All other identifiers (such as
     * {@code dataset} or {@code generation}) reject {@code /} as well.</p>
     */
    public static String validateSafeIdentifier(String label, String value) {
        return validateSafeIdentifier(label, value, "documentId".equals(label));
    }

    /**
     * Validates a hierarchical {@code documentId}, allowing clean relative {@code /} segments while
     * strictly rejecting traversal, absolute paths, backslashes, drive prefixes, and control chars.
     */
    public static String validateSafeDocumentId(String documentId) {
        return validateSafeIdentifier("documentId", documentId, true);
    }

    /**
     * Validates an identifier with optional hierarchical {@code /} segment support.
     */
    public static String validateSafeIdentifier(String label, String value, boolean allowHierarchy) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(label + " must not be null or blank");
        }
        String trimmed = value.trim();
        if (".".equals(trimmed) || "..".equals(trimmed) || trimmed.contains("..")) {
            throw new IllegalArgumentException("Invalid " + label + " (path traversal not allowed): " + value);
        }
        if (trimmed.length() >= 2 && isAsciiLetter(trimmed.charAt(0)) && trimmed.charAt(1) == ':') {
            throw new IllegalArgumentException("Invalid " + label + " (drive prefix not allowed): " + value);
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c == '\\' || c == '\0' || c < 0x20 || c == 0x7F) {
                throw new IllegalArgumentException("Invalid " + label + " (illegal path character): " + value);
            }
            if (!allowHierarchy && c == '/') {
                throw new IllegalArgumentException("Invalid " + label + " (illegal path character): " + value);
            }
        }
        if (allowHierarchy) {
            if (trimmed.startsWith("/") || trimmed.endsWith("/") || trimmed.contains("//")) {
                throw new IllegalArgumentException("Invalid " + label + " (illegal hierarchical path): " + value);
            }
            String[] segments = trimmed.split("/", -1);
            for (String segment : segments) {
                if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                    throw new IllegalArgumentException("Invalid " + label + " (illegal path segment): " + value);
                }
            }
        }
        return trimmed;
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    /**
     * Maps a validated dataset name to a collision-free, case-insensitive-filesystem-safe key.
     */
    public static String toDatasetKey(String normalizedDataset) {
        if (normalizedDataset == null || normalizedDataset.isEmpty()) {
            return DEFAULT_DATASET_KEY;
        }
        return toHashedKey("ds", normalizedDataset);
    }

    /**
     * Maps a validated document ID to a collision-free, case-insensitive-filesystem-safe key.
     */
    public static String toDocumentKey(String documentId) {
        String valid = validateSafeIdentifier("documentId", documentId);
        return toHashedKey("doc", valid);
    }

    /**
     * Resolves path segments strictly beneath {@code rootDir}, failing closed if normalization escapes root.
     */
    public static Path safeResolve(Path rootDir, String... segments) {
        if (rootDir == null) {
            throw new IllegalArgumentException("rootDir is required");
        }
        Path normalizedRoot = rootDir.toAbsolutePath().normalize();
        Path current = normalizedRoot;
        if (segments != null) {
            for (String segment : segments) {
                if (segment == null || segment.trim().isEmpty()) {
                    throw new IllegalArgumentException("Path segment must not be null or blank");
                }
                current = current.resolve(segment);
            }
        }
        Path resolved = current.toAbsolutePath().normalize();
        if (!resolved.startsWith(normalizedRoot)) {
            throw new IllegalArgumentException("Resolved path escapes store rootDir: " + resolved);
        }
        return resolved;
    }

    /**
     * Atomically writes bytes to {@code target} via a sibling temp file and move/replace.
     */
    public static void atomicWriteBytes(Path target, byte[] bytes) throws IOException {
        if (target == null) {
            throw new IllegalArgumentException("target path is required");
        }
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path fileName = target.getFileName();
        String baseName = fileName == null ? "store" : fileName.toString();
        Path temp = target.resolveSibling(baseName + "." + UUID.randomUUID().toString() + ".tmp");
        try {
            Files.write(temp, bytes == null ? new byte[0] : bytes);
            atomicMove(temp, target);
        } catch (IOException e) {
            deleteQuietly(temp);
            throw e;
        } catch (RuntimeException e) {
            deleteQuietly(temp);
            throw e;
        }
    }

    /**
     * Atomically writes a UTF-8 string to {@code target}.
     */
    public static void atomicWriteUtf8(Path target, String content) throws IOException {
        byte[] bytes = content == null ? new byte[0] : content.getBytes(StandardCharsets.UTF_8);
        atomicWriteBytes(target, bytes);
    }

    /**
     * Moves {@code source} to {@code target} atomically where supported, with Windows-safe fallback
     * and short retry on transient {@link AccessDeniedException}.
     */
    public static void atomicMove(Path source, Path target) throws IOException {
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        IOException lastFailure = null;
        for (int attempt = 0; attempt < MOVE_RETRY_ATTEMPTS; attempt++) {
            try {
                Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                return;
            } catch (AtomicMoveNotSupportedException ignored) {
                try {
                    Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
                    return;
                } catch (AccessDeniedException retryable) {
                    lastFailure = retryable;
                }
            } catch (AccessDeniedException retryable) {
                lastFailure = retryable;
                try {
                    Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
                    return;
                } catch (AccessDeniedException stillLocked) {
                    lastFailure = stillLocked;
                }
            }
            sleepQuietly(MOVE_RETRY_SLEEP_MS * (attempt + 1));
        }
        if (lastFailure != null) {
            throw lastFailure;
        }
    }

    /**
     * Recursively deletes a file or directory if it exists.
     */
    public static void deleteRecursively(Path target) throws IOException {
        if (target == null || !Files.exists(target)) {
            return;
        }
        Files.walkFileTree(target, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.deleteIfExists(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                Files.deleteIfExists(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /**
     * Best-effort recursive deletion that swallows I/O exceptions.
     */
    public static void deleteQuietly(Path target) {
        if (target == null) {
            return;
        }
        try {
            deleteRecursively(target);
        } catch (IOException ignored) {
            // Best-effort cleanup of temp/stale artifacts.
        }
    }

    public static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest((value == null ? "" : value).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                String hex = Integer.toHexString(b & 0xff);
                if (hex.length() == 1) {
                    sb.append('0');
                }
                sb.append(hex);
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available", e);
        }
    }

    /**
     * Compiles a {@link FilterExpression} and optional legacy {@code exactFilters} map into a
     * strict fail-closed predicate. Unlike {@link FilterExpression#fromMap(Map)}, entries with
     * {@code null} values are preserved as {@code EQ(key, null)} (fail-closed) and entries with
     * null/blank keys mark the entire compiled filter as unsatisfiable so malformed maps never
     * fail open or broaden deletes/queries.
     */
    public static CompiledFilter compileFilter(FilterExpression expression, Map<String, Object> exactFilters) {
        boolean hasMap = exactFilters != null && !exactFilters.isEmpty();
        if (expression == null && !hasMap) {
            return CompiledFilter.UNFILTERED;
        }
        if (!hasMap) {
            return new CompiledFilter(true, false, expression);
        }
        List<FilterExpression> clauses = new ArrayList<FilterExpression>(exactFilters.size() + 1);
        if (expression != null) {
            clauses.add(expression);
        }
        for (Map.Entry<String, Object> entry : exactFilters.entrySet()) {
            if (entry == null || entry.getKey() == null || entry.getKey().trim().isEmpty()) {
                return CompiledFilter.MATCH_NONE;
            }
            String key = entry.getKey().trim();
            Object val = entry.getValue();
            if (val == null) {
                clauses.add(FilterExpression.eq(key, null));
            } else if (val instanceof Collection) {
                clauses.add(FilterExpression.containsAny(key, (Collection<?>) val));
            } else if (val instanceof Object[]) {
                clauses.add(FilterExpression.containsAny(key, (Object[]) val));
            } else {
                clauses.add(FilterExpression.eq(key, val));
            }
        }
        FilterExpression combined = FilterExpression.and(clauses);
        if (combined == null) {
            return CompiledFilter.MATCH_NONE;
        }
        return new CompiledFilter(true, false, combined);
    }

    /**
     * Pre-compiled fail-closed filter predicate for local file RAG stores.
     */
    public static final class CompiledFilter {

        private static final CompiledFilter UNFILTERED = new CompiledFilter(false, false, null);
        private static final CompiledFilter MATCH_NONE = new CompiledFilter(true, true, null);

        private final boolean active;
        private final boolean matchNone;
        private final FilterExpression expression;

        private CompiledFilter(boolean active, boolean matchNone, FilterExpression expression) {
            this.active = active;
            this.matchNone = matchNone;
            this.expression = expression;
        }

        public boolean isActive() {
            return active;
        }

        public boolean isMatchNone() {
            return matchNone;
        }

        public boolean matchesForSearch(Map<String, Object> metadata) {
            if (!active) {
                return true;
            }
            if (matchNone || expression == null) {
                return false;
            }
            return FilterEvaluator.matches(metadata, expression);
        }

        public boolean matchesForTargetedOp(Map<String, Object> metadata) {
            if (!active || matchNone || expression == null) {
                return false;
            }
            return FilterEvaluator.matches(metadata, expression);
        }
    }

    private static String toHashedKey(String prefix, String raw) {
        StringBuilder slug = new StringBuilder();
        for (int i = 0; i < raw.length() && slug.length() < MAX_SLUG_LENGTH; i++) {
            char c = raw.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '_') {
                slug.append(c);
            } else if (c >= 'A' && c <= 'Z') {
                slug.append(Character.toLowerCase(c));
            } else if ((c == '.' || c == '/') && slug.length() > 0 && slug.charAt(slug.length() - 1) != '_') {
                slug.append('_');
            }
        }
        String hash = sha256Hex(raw).substring(0, 16);
        String slugStr = slug.toString().toLowerCase(Locale.ROOT);
        if (slugStr.isEmpty()) {
            return prefix + "_" + hash;
        }
        return slugStr + "_" + hash;
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }
}
