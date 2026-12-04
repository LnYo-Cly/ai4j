package io.github.lnyocly.ai4j.rag;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class DefaultRagContextAssembler implements RagContextAssembler {

    @Override
    public RagContext assemble(RagQuery query, List<RagHit> hits) {
        if (hits == null || hits.isEmpty()) {
            return RagContext.builder()
                    .text("")
                    .citations(Collections.<RagCitation>emptyList())
                    .build();
        }

        String delimiter = query == null || query.getDelimiter() == null ? "\n\n" : query.getDelimiter();
        boolean includeCitations = query == null || query.isIncludeCitations();

        List<RagCitation> citations = new ArrayList<RagCitation>();
        StringBuilder context = new StringBuilder();
        int index = 1;
        for (RagHit hit : hits) {
            if (hit == null || hit.getContent() == null || hit.getContent().trim().isEmpty()) {
                continue;
            }
            String displaySnippet = trimToNull(hit.getDisplayContent()) != null ? hit.getDisplayContent() : hit.getContent();
            RagCitation citation = RagCitation.builder()
                    .citationId("S" + index)
                    .documentId(hit.getDocumentId())
                    .chunkId(hit.getId())
                    .sourceName(hit.getSourceName())
                    .sourcePath(hit.getSourcePath())
                    .sourceUri(hit.getSourceUri())
                    .pageNumber(hit.getPageNumber())
                    .pageEnd(hit.getPageEnd())
                    .sectionTitle(hit.getSectionTitle())
                    .sectionPath(hit.getSectionPath() == null ? null : new ArrayList<String>(hit.getSectionPath()))
                    .charStart(hit.getCharStart())
                    .charEnd(hit.getCharEnd())
                    .bboxes(hit.getBboxes() == null ? null : new ArrayList<RagBoundingBox>(hit.getBboxes()))
                    .mediaRefs(hit.getMediaRefs() == null ? null : new ArrayList<RagMediaRef>(hit.getMediaRefs()))
                    .score(hit.getScore())
                    .entityLabel(hit.getEntityLabel())
                    .version(hit.getVersion())
                    .knowledgeLayer(hit.getKnowledgeLayer())
                    .snippet(displaySnippet)
                    .build();
            citations.add(citation);

            if (context.length() > 0) {
                context.append(delimiter);
            }
            if (includeCitations) {
                context.append("[").append(citation.getCitationId()).append("] ");
                appendSourceLabel(context, citation);
                context.append("\n");
            }
            context.append(hit.getContent());
            appendMediaHints(context, citation.getMediaRefs());
            index++;
        }

        return RagContext.builder()
                .text(context.toString())
                .citations(citations)
                .build();
    }

    private void appendSourceLabel(StringBuilder builder, RagCitation citation) {
        String sourceName = trimToNull(citation.getSourceName());
        String sourcePath = trimToNull(citation.getSourcePath());
        if (sourceName != null) {
            builder.append(sourceName);
        } else if (sourcePath != null) {
            builder.append(sourcePath);
        } else {
            builder.append("source");
        }
        if (citation.getPageNumber() != null) {
            builder.append(" / p.").append(citation.getPageNumber());
        }
        String sectionTitle = trimToNull(citation.getSectionTitle());
        if (sectionTitle != null) {
            builder.append(" / ").append(sectionTitle);
        }
        String entityLabel = trimToNull(citation.getEntityLabel());
        if (entityLabel != null) {
            builder.append(" / ").append(entityLabel);
        }
    }

    private void appendMediaHints(StringBuilder builder, List<RagMediaRef> mediaRefs) {
        if (mediaRefs == null || mediaRefs.isEmpty()) {
            return;
        }
        for (RagMediaRef ref : mediaRefs) {
            if (ref == null || trimToNull(ref.getAssetId()) == null) {
                continue;
            }
            builder.append("\n[IMG:").append(ref.getAssetId().trim()).append("]");
            String caption = trimToNull(ref.getCaption());
            if (caption != null) {
                builder.append(" ").append(caption);
            }
        }
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
