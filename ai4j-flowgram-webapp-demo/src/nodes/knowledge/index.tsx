import { nanoid } from 'nanoid';

import { WorkflowNodeType } from '../constants';
import { FlowNodeRegistry } from '../../typings';
import iconKnowledge from '../../assets/icon-knowledge.svg';
import { defaultFormMeta } from '../default-form-meta';
import { createKnowledgeNodeData, KNOWLEDGE_NODE_DESCRIPTION } from './schema';

let index = 0;

export const KnowledgeNodeRegistry: FlowNodeRegistry = {
  type: WorkflowNodeType.Knowledge,
  info: {
    icon: iconKnowledge,
    description: KNOWLEDGE_NODE_DESCRIPTION,
  },
  meta: {
    size: {
      width: 360,
      height: 420,
    },
  },
  onAdd() {
    return {
      id: `knowledge_${nanoid(5)}`,
      type: WorkflowNodeType.Knowledge,
      data: createKnowledgeNodeData(`Knowledge_${++index}`),
    };
  },
  formMeta: defaultFormMeta,
};
