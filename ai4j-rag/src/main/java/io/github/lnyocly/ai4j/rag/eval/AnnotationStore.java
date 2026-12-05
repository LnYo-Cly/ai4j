package io.github.lnyocly.ai4j.rag.eval;

import java.util.List;

/**
 * Pluggable persistence SPI for human-in-the-loop {@link AnnotationCase} records.
 */
public interface AnnotationStore {

    AnnotationCase save(AnnotationCase annotationCase);

    List<AnnotationCase> saveAll(List<AnnotationCase> cases);

    AnnotationCase findById(String caseId);

    List<AnnotationCase> listAll();

    List<AnnotationCase> listByStatus(AnnotationCase.Status status);
}
