package io.github.lnyocly.ai4j.rag.eval;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Versioned evaluation dataset supporting UTF-8 JSONL persistence and promotion from approved
 * {@link AnnotationCase} records.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public class EvalDataset {

    private static final String HEADER_MARKER = "_datasetHeader";

    private String name;

    private String version;

    private String description;

    @Builder.Default
    private List<EvalCase> cases = Collections.emptyList();

    /**
     * Persists this dataset to a UTF-8 JSONL file (header metadata line followed by one JSON line per {@link EvalCase}).
     */
    public void saveJsonl(Path path) throws IOException {
        if (path == null) {
            throw new IllegalArgumentException("path must not be null");
        }
        Path parent = path.getParent();
        if (parent != null && !Files.exists(parent)) {
            Files.createDirectories(parent);
        }
        try (BufferedWriter writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
            Map<String, Object> header = new LinkedHashMap<String, Object>();
            header.put(HEADER_MARKER, Boolean.TRUE);
            if (name != null) {
                header.put("name", name);
            }
            if (version != null) {
                header.put("version", version);
            }
            if (description != null) {
                header.put("description", description);
            }
            writer.write(JsonCodec.toJson(header));
            writer.newLine();
            if (cases != null) {
                for (EvalCase evalCase : cases) {
                    if (evalCase == null) {
                        continue;
                    }
                    writer.write(JsonCodec.toJson(evalCase));
                    writer.newLine();
                }
            }
        }
    }

    /**
     * Loads a dataset from a UTF-8 JSONL file. Supports both files written by {@link #saveJsonl(Path)}
     * and plain JSONL files containing one {@link EvalCase} object per line.
     */
    public static EvalDataset loadJsonl(Path path) throws IOException {
        if (path == null) {
            throw new IllegalArgumentException("path must not be null");
        }
        String datasetName = defaultNameFromPath(path);
        String datasetVersion = "1.0";
        String datasetDescription = null;
        List<EvalCase> loadedCases = new ArrayList<EvalCase>();

        try (BufferedReader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                JsonNode node = JsonCodec.readTree(trimmed);
                if (node != null && node.isObject() && node.path(HEADER_MARKER).asBoolean(false)) {
                    if (node.hasNonNull("name")) {
                        datasetName = node.get("name").asText();
                    }
                    if (node.hasNonNull("version")) {
                        datasetVersion = node.get("version").asText();
                    }
                    if (node.hasNonNull("description")) {
                        datasetDescription = node.get("description").asText();
                    }
                    continue;
                }
                EvalCase evalCase = JsonCodec.fromJson(trimmed, EvalCase.class);
                if (evalCase != null) {
                    loadedCases.add(evalCase);
                }
            }
        }

        return EvalDataset.builder()
                .name(datasetName)
                .version(datasetVersion)
                .description(datasetDescription)
                .cases(loadedCases)
                .build();
    }

    public static EvalDataset fromApprovedAnnotations(List<AnnotationCase> annotations) {
        return fromApprovedAnnotations("approved-annotations", "1.0", "Promoted from approved annotation cases", annotations);
    }

    public static EvalDataset fromApprovedAnnotations(String name,
                                                      String version,
                                                      String description,
                                                      List<AnnotationCase> annotations) {
        List<EvalCase> promoted = new ArrayList<EvalCase>();
        if (annotations != null) {
            for (AnnotationCase annotation : annotations) {
                if (annotation == null
                        || annotation.getStatus() != AnnotationCase.Status.APPROVED
                        || annotation.getEvalCase() == null) {
                    continue;
                }
                EvalCase base = annotation.getEvalCase();
                Set<String> mergedChunkIds = new LinkedHashSet<String>();
                if (base.getExpectedChunkIds() != null) {
                    for (String id : base.getExpectedChunkIds()) {
                        if (id != null && !id.trim().isEmpty()) {
                            mergedChunkIds.add(id.trim());
                        }
                    }
                }
                if (annotation.getPositiveChunkIds() != null) {
                    for (String id : annotation.getPositiveChunkIds()) {
                        if (id != null && !id.trim().isEmpty()) {
                            mergedChunkIds.add(id.trim());
                        }
                    }
                }
                String resolvedCaseId = (base.getCaseId() == null || base.getCaseId().trim().isEmpty())
                        ? annotation.getAnnotationId()
                        : base.getCaseId();
                promoted.add(base.toBuilder()
                        .caseId(resolvedCaseId)
                        .expectedChunkIds(new ArrayList<String>(mergedChunkIds))
                        .build());
            }
        }
        return EvalDataset.builder()
                .name(name == null || name.trim().isEmpty() ? "approved-annotations" : name.trim())
                .version(version == null || version.trim().isEmpty() ? "1.0" : version.trim())
                .description(description)
                .cases(promoted)
                .build();
    }

    private static String defaultNameFromPath(Path path) {
        Path fileName = path.getFileName();
        if (fileName == null) {
            return "dataset";
        }
        String raw = fileName.toString();
        int dot = raw.lastIndexOf('.');
        return dot > 0 ? raw.substring(0, dot) : raw;
    }
}
