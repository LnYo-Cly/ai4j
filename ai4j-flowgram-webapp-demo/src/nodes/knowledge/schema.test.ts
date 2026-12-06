import * as assert from 'node:assert/strict';
import * as fs from 'node:fs';
import * as path from 'node:path';

import { normalizeWorkflowForBackend } from '../../utils/backend-workflow';
import {
  createKnowledgeNodeData,
  DEFAULT_KNOWLEDGE_DATASET,
  DEFAULT_KNOWLEDGE_RETRIEVAL_MODE,
  DEFAULT_KNOWLEDGE_TOP_K,
  KNOWLEDGE_NODE_DESCRIPTION,
  KNOWLEDGE_RETRIEVAL_MODES,
} from './schema';

const runTest = (name: string, testBody: () => void): void => {
  testBody();
  console.log(`ok - ${name}`);
};

runTest('knowledge node schema uses unified RAG fields with zero legacy Pinecone placeholders', () => {
  assert.equal(KNOWLEDGE_NODE_DESCRIPTION.toLowerCase().includes('pinecone'), false);
  assert.deepEqual([...KNOWLEDGE_RETRIEVAL_MODES], ['hybrid', 'dense', 'bm25']);

  const data = createKnowledgeNodeData('Knowledge_1');
  const serialized = JSON.stringify(data).toLowerCase();
  assert.equal(serialized.includes('pinecone'), false);
  assert.equal(serialized.includes('glm-coding'), false);
  assert.equal(serialized.includes('embedding-3'), false);

  assert.deepEqual(data.inputs.required, ['dataset', 'query']);
  assert.equal(data.inputsValues.dataset.content, DEFAULT_KNOWLEDGE_DATASET);
  assert.equal(data.inputsValues.retrievalMode.content, DEFAULT_KNOWLEDGE_RETRIEVAL_MODE);
  assert.equal(data.inputsValues.topK.content, DEFAULT_KNOWLEDGE_TOP_K);
  assert.equal(data.inputsValues.filter.content, '');

  assert.ok(data.outputs.properties.context);
  assert.ok(data.outputs.properties.citations);
  assert.ok(data.outputs.properties.confidenceStatus);
  assert.ok(data.outputs.properties.matches);
  assert.ok(data.outputs.properties.count);
});

runTest('knowledge node normalizes cleanly for backend RagService executor', () => {
  const knowledgeData = createKnowledgeNodeData('Knowledge_1');
  const normalized = normalizeWorkflowForBackend({
    nodes: [
      {
        id: 'start_0',
        type: 'start',
        data: { title: 'Start' },
      },
      {
        id: 'knowledge_0',
        type: 'KNOWLEDGE',
        data: knowledgeData,
      },
      {
        id: 'end_0',
        type: 'end',
        data: { title: 'End' },
      },
    ],
    edges: [
      { sourceNodeID: 'start_0', targetNodeID: 'knowledge_0' },
      { sourceNodeID: 'knowledge_0', targetNodeID: 'end_0' },
    ],
  });

  const knowledgeNode = normalized.nodes.find((node) => node.id === 'knowledge_0');
  assert.ok(knowledgeNode, 'knowledge_0 node must exist after normalization');
  assert.equal(knowledgeNode.type, 'KNOWLEDGE');

  const nodeJson = JSON.stringify(knowledgeNode.data).toLowerCase();
  assert.equal(nodeJson.includes('pinecone'), false);
  assert.equal(nodeJson.includes('glm-coding'), false);
  assert.equal(nodeJson.includes('embedding-3'), false);

  const inputsValues = (knowledgeNode.data as { inputsValues: Record<string, { content?: unknown }> })
    .inputsValues;
  assert.equal(inputsValues.dataset.content, 'default');
  assert.equal(inputsValues.retrievalMode.content, 'hybrid');
  assert.equal(inputsValues.topK.content, 5);
  assert.equal(inputsValues.filter.content, '');
});

runTest('knowledge-qa template uses unified RAG dataset/retrievalMode/filter config without Pinecone', () => {
  const templatesPath = path.resolve(process.cwd(), 'src/data/workflow-templates.ts');
  const source = fs.readFileSync(templatesPath, 'utf8');
  const startIdx = source.indexOf("id: 'knowledge-qa'");
  assert.ok(startIdx >= 0, 'knowledge-qa template must exist in workflow-templates.ts');
  const nextTemplateIdx = source.indexOf('export const workflowTemplates', startIdx);
  const section = source.slice(startIdx, nextTemplateIdx > startIdx ? nextTemplateIdx : undefined);
  const lower = section.toLowerCase();

  assert.equal(lower.includes('pinecone'), false);
  assert.equal(lower.includes('glm-coding'), false);
  assert.equal(lower.includes('embedding-3'), false);
  assert.equal(section.includes("dataset: constantValue('default')"), true);
  assert.equal(section.includes("retrievalMode: constantValue('hybrid')"), true);
  assert.equal(section.includes('topK: constantValue(5)'), true);
  assert.equal(section.includes("filter: constantValue('')"), true);
  assert.equal(section.includes('confidenceStatus'), true);
});
