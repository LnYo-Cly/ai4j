package io.github.lnyocly.ai4j.rag.tuning;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.List;

/**
 * Contrastive training triplet ({@code query}, {@code positive}, {@code hardNegatives}) for
 * domain-specific embedding and reranker fine-tuning.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public class HardNegativeTriplet {

    private String query;

    private String positive;

    @Builder.Default
    private List<String> hardNegatives = Collections.emptyList();

    private String sourceCaseId;

    private String reason;
}
