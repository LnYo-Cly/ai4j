package io.github.lnyocly.ai4j.rag;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Frontend-ready PDF / document highlight bounding box.
 * Page numbers are strictly 1-based and coordinates default to normalized {@code [0, 1]} space
 * so PDF.js or canvas viewers can multiply directly by rendered page width and height.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RagBoundingBox {

    public static final String COORD_NORMALIZED_0_1 = "NORMALIZED_0_1";
    public static final String COORD_NORMALIZED_0_1000 = "NORMALIZED_0_1000";
    public static final String COORD_PDF_POINTS = "PDF_POINTS";

    /** 1-based page index. */
    private Integer page;

    private Double x1;

    private Double y1;

    private Double x2;

    private Double y2;

    @Builder.Default
    private String coordSpace = COORD_NORMALIZED_0_1;

    /**
     * Converts MinerU 0..1000 normalized coordinates to canonical {@code [0, 1]} space.
     */
    public static RagBoundingBox fromNormalized1000(int page1Based, double x1, double y1, double x2, double y2) {
        return RagBoundingBox.builder()
                .page(Integer.valueOf(Math.max(1, page1Based)))
                .x1(Double.valueOf(clamp01(x1 / 1000.0d)))
                .y1(Double.valueOf(clamp01(y1 / 1000.0d)))
                .x2(Double.valueOf(clamp01(x2 / 1000.0d)))
                .y2(Double.valueOf(clamp01(y2 / 1000.0d)))
                .coordSpace(COORD_NORMALIZED_0_1)
                .build();
    }

    private static double clamp01(double value) {
        if (value < 0.0d) {
            return 0.0d;
        }
        if (value > 1.0d) {
            return 1.0d;
        }
        return value;
    }
}
