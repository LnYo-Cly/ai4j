export type KnowledgeRetrievalMode = 'hybrid' | 'dense' | 'bm25';

export const KNOWLEDGE_NODE_DESCRIPTION =
  'Retrieve grounded passages and citations from the configured RAG knowledge base.';

export const KNOWLEDGE_RETRIEVAL_MODES: readonly KnowledgeRetrievalMode[] = [
  'hybrid',
  'dense',
  'bm25',
];

export const DEFAULT_KNOWLEDGE_DATASET = 'default';
export const DEFAULT_KNOWLEDGE_TOP_K = 5;
export const DEFAULT_KNOWLEDGE_RETRIEVAL_MODE: KnowledgeRetrievalMode = 'hybrid';
export const DEFAULT_KNOWLEDGE_DELIMITER = '\n\n';

export function createKnowledgeNodeData(title: string) {
  return {
    title,
    inputsValues: {
      dataset: {
        type: 'constant' as const,
        content: DEFAULT_KNOWLEDGE_DATASET,
      },
      query: {
        type: 'template' as const,
        content: '',
      },
      retrievalMode: {
        type: 'constant' as const,
        content: DEFAULT_KNOWLEDGE_RETRIEVAL_MODE,
      },
      topK: {
        type: 'constant' as const,
        content: DEFAULT_KNOWLEDGE_TOP_K,
      },
      filter: {
        type: 'constant' as const,
        content: '',
      },
      delimiter: {
        type: 'constant' as const,
        content: DEFAULT_KNOWLEDGE_DELIMITER,
      },
    },
    inputs: {
      type: 'object',
      required: ['dataset', 'query'],
      properties: {
        dataset: {
          type: 'string',
        },
        query: {
          type: 'string',
        },
        retrievalMode: {
          type: 'string',
        },
        topK: {
          type: 'integer',
        },
        filter: {
          type: 'string',
        },
        delimiter: {
          type: 'string',
        },
      },
    },
    outputs: {
      type: 'object',
      properties: {
        context: {
          type: 'string',
        },
        citations: {
          type: 'array',
        },
        confidenceStatus: {
          type: 'string',
        },
        count: {
          type: 'integer',
        },
        matches: {
          type: 'array',
        },
      },
    },
  };
}
