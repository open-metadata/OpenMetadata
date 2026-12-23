/*
 *  Copyright 2025 Collate.
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

import { SlideoutMenu } from '@openmetadata/ui-core-components';
import React, { useCallback, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Edge, Node } from 'reactflow';
import { EntityType } from '../../../enums/entity.enum';
import { NodeSubType } from '../../../generated/governance/workflows/elements/nodeSubType';
import { NodeType } from '../../../generated/governance/workflows/elements/nodeType';
import { WorkflowDefinition } from '../../../generated/governance/workflows/workflowDefinition';
import { WorkflowMetadata } from '../../../interface/workflow-builder-components.interface';
import { WorkflowTriggerFieldsConfig } from '../../../rest/metadataTypeAPI';
import { useDrawerHeader } from '../../common/atoms/drawer/useDrawerHeader';
import { FormFooterSlotContext } from './forms/FormFooterSlot';
import { TaskNodeFormRenderer } from './forms/TaskNodeFormRenderer';
import { NodeConfigSidebar } from './NodeConfigSidebar';

const CHECK_NODE_SUB_TYPES = new Set<NodeSubType | undefined>([
  NodeSubType.CheckEntityAttributesTask,
  NodeSubType.CheckChangeDescriptionTask,
  NodeSubType.DataCompletenessTask,
]);

interface NodeFormSidebarProps {
  node: Node | null;
  isOpen: boolean;
  onClose: () => void;
  onSave: (nodeId: string, config: Record<string, unknown>) => void;
  workflowDefinition?: WorkflowDefinition | null;
  workflowMetadata?: WorkflowMetadata;
  onWorkflowUpdate?: (definition: WorkflowDefinition) => void;
  onWorkflowMetadataUpdate?: (metadata: WorkflowMetadata) => void;
  setNodes?: (nodes: Node[] | ((nodes: Node[]) => Node[])) => void;
  setEdges?: (edges: Edge[] | ((edges: Edge[]) => Edge[])) => void;
  triggerFieldsConfig: WorkflowTriggerFieldsConfig;
  isEnforceMode?: boolean;
  hasGitSinkNode?: boolean;
  currentWorkflowConfig?: {
    dataAssets?: string[];
    triggerType?: string;
  };
}

const isStartNode = (node: Node | null): boolean => {
  return (
    node?.type === NodeType.StartEvent ||
    node?.data?.subType === NodeSubType.StartEvent
  );
};

const getDataAssetEntityTypes = (
  currentWorkflowConfig?: NodeFormSidebarProps['currentWorkflowConfig']
): EntityType[] | null => {
  if (
    currentWorkflowConfig?.dataAssets &&
    currentWorkflowConfig.dataAssets.length > 0
  ) {
    return currentWorkflowConfig.dataAssets as EntityType[];
  }

  return null;
};

const getTriggerConfig = (workflowDefinition?: WorkflowDefinition | null) => {
  const trigger = workflowDefinition?.trigger;

  if (!trigger) {
    return null;
  }

  const isTriggerObject =
    typeof trigger === 'object' && trigger !== null && !Array.isArray(trigger);

  return isTriggerObject ? trigger.config : null;
};

const getEntityTypesFromTriggerConfig = (
  triggerConfig: ReturnType<typeof getTriggerConfig>
): EntityType[] | null => {
  if (!triggerConfig) {
    return null;
  }

  const singleEntityType = triggerConfig.entityType;
  const multipleEntityTypes = triggerConfig.entityTypes;

  if (multipleEntityTypes && Array.isArray(multipleEntityTypes)) {
    return multipleEntityTypes as EntityType[];
  }

  if (singleEntityType) {
    return [singleEntityType as EntityType];
  }

  return null;
};

const resolveEntityTypes = (
  workflowDefinition?: WorkflowDefinition | null,
  currentWorkflowConfig?: NodeFormSidebarProps['currentWorkflowConfig']
): EntityType[] => {
  const dataAssetEntityTypes = getDataAssetEntityTypes(currentWorkflowConfig);

  if (dataAssetEntityTypes) {
    return dataAssetEntityTypes;
  }

  const triggerEntityTypes = getEntityTypesFromTriggerConfig(
    getTriggerConfig(workflowDefinition)
  );

  if (triggerEntityTypes) {
    return triggerEntityTypes;
  }

  return [EntityType.ALL];
};

export const NodeFormSidebar: React.FC<NodeFormSidebarProps> = ({
  node,
  isOpen,
  onClose,
  onSave,
  workflowDefinition,
  workflowMetadata,
  onWorkflowUpdate,
  onWorkflowMetadataUpdate,
  setNodes,
  setEdges,
  triggerFieldsConfig,
  isEnforceMode,
  hasGitSinkNode,
  currentWorkflowConfig,
}) => {
  const { t } = useTranslation();
  const [footerSlot, setFooterSlot] = useState<HTMLDivElement | null>(null);

  const entityTypes = useMemo(
    () => resolveEntityTypes(workflowDefinition, currentWorkflowConfig),
    [workflowDefinition, currentWorkflowConfig]
  );

  const handleDeleteNode = useCallback(
    (nodeId: string) => {
      if (setNodes) {
        setNodes((nodes) => nodes.filter((n) => n.id !== nodeId));
      }
      if (setEdges) {
        setEdges((edges) =>
          edges.filter((e) => e.source !== nodeId && e.target !== nodeId)
        );
      }
      if (workflowDefinition && onWorkflowUpdate) {
        const updatedDefinition = {
          ...workflowDefinition,
          nodes:
            workflowDefinition.nodes?.filter((n) => n.name !== nodeId) || [],
          edges:
            workflowDefinition.edges?.filter(
              (e) => e.from !== nodeId && e.to !== nodeId
            ) || [],
        };
        onWorkflowUpdate(updatedDefinition);
      }
    },
    [setNodes, setEdges, workflowDefinition, onWorkflowUpdate]
  );

  const { drawerHeader } = useDrawerHeader({
    title: isStartNode(node)
      ? t('label.workflow-configuration')
      : node?.data?.displayName ||
        node?.data?.label ||
        t('label.node-configuration'),
    subtitle: t(
      CHECK_NODE_SUB_TYPES.has(node?.data?.subType)
        ? 'message.workflow-check-node-drawer-subtitle'
        : 'message.workflow-node-drawer-subtitle'
    ),
    onClose,
  });

  if (!node) {
    return null;
  }

  if (isStartNode(node)) {
    return (
      <NodeConfigSidebar
        hasGitSinkNode={hasGitSinkNode}
        isOpen={isOpen}
        node={node}
        setEdges={setEdges}
        setNodes={setNodes}
        triggerFieldsConfig={triggerFieldsConfig}
        workflowDefinition={workflowDefinition || null}
        workflowMetadata={workflowMetadata}
        onClose={onClose}
        onSave={onSave}
        onWorkflowMetadataUpdate={onWorkflowMetadataUpdate}
        onWorkflowUpdate={
          onWorkflowUpdate ||
          (() => {
            return;
          })
        }
      />
    );
  }

  return (
    <SlideoutMenu
      className="tw:z-9999"
      data-testid="node-config-sidebar"
      isOpen={isOpen}
      variant="floating"
      width={640}
      onOpenChange={(open) => {
        if (!open) {
          onClose();
        }
      }}>
      {({ close }) => (
        <>
          {drawerHeader}
          <FormFooterSlotContext.Provider value={footerSlot}>
            <SlideoutMenu.Content>
              <TaskNodeFormRenderer
                entityTypes={entityTypes}
                isEnforceMode={isEnforceMode}
                node={node}
                onClose={close}
                onDelete={setNodes && setEdges ? handleDeleteNode : undefined}
                onSave={onSave}
              />
            </SlideoutMenu.Content>
          </FormFooterSlotContext.Provider>
          <SlideoutMenu.Footer>
            <div className="tw:w-full" ref={setFooterSlot} />
          </SlideoutMenu.Footer>
        </>
      )}
    </SlideoutMenu>
  );
};
