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
import { AxiosError } from 'axios';
import React, { useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Node } from 'reactflow';
import {
  AVAILABLE_OPTIONS,
  DEFAULT_QUALITY_BANDS,
  WorkflowType,
} from '../../../constants/WorkflowBuilder.constants';
import { useWorkflowModeContext } from '../../../contexts/WorkflowModeContext';
import {
  BackendNodeConfig,
  DataAssetFilter,
  NodeConfig,
  NodeConfigSidebarProps,
} from '../../../interface/workflow-builder-components.interface';
import { getCustomPropertiesByEntityType } from '../../../rest/metadataTypeAPI';
import {
  convertDisplayToBackendTriggerType,
  getInitialNodeConfig,
  getNodeTitle,
  isStartNode,
} from '../../../utils/NodeUtils';
import { showErrorToast } from '../../../utils/ToastUtils';
import {
  buildEntityFieldGroups,
  getGitSinkTriggerNodeConfig,
  getTriggerDataAssets,
  isIncidentSettingsWorkflow,
  validateWorkflowConfig,
  withExtensionPrefix,
} from '../../../utils/WorkflowConfigUtils';
import {
  reconcileDataAssetFilters,
  serializeDataAssetFilters,
  serializeEventBasedFilters,
  serializePeriodicBatchFilters,
} from '../../../utils/WorkflowSerializationUtils';
import { useDrawerFooter } from '../../common/atoms/drawer/useDrawerFooter';
import { useDrawerHeader } from '../../common/atoms/drawer/useDrawerHeader';
import { WorkflowConfigFormV1 } from './forms/WorkflowConfigFormV1';

// An unset flag means on, matching the workflow definition's default.
const resolveAutoAssignOwners = (
  node: Node,
  workflowDefinition: NodeConfigSidebarProps['workflowDefinition']
): boolean =>
  node.data?.autoAssignOwners ??
  (node.data?.config as NodeConfig | undefined)?.autoAssignOwners ??
  workflowDefinition?.config?.autoAssignOwners ??
  true;

const computeStartNodeConfig = (
  node: Node,
  workflowDefinition: NodeConfigSidebarProps['workflowDefinition'],
  workflowMetadata: NodeConfigSidebarProps['workflowMetadata'],
  localName: string | null,
  localDescription: string | null
): NodeConfig => {
  const baseConfig: NodeConfig = {
    ...getInitialNodeConfig(node, workflowDefinition, null),
    ...(isIncidentSettingsWorkflow(workflowDefinition) && {
      autoAssignOwners: resolveAutoAssignOwners(node, workflowDefinition),
    }),
  };

  if (workflowMetadata) {
    const configWithMetadata = {
      ...baseConfig,
      name: workflowMetadata.displayName || baseConfig.name,
      description: workflowMetadata.description || baseConfig.description,
    };

    return {
      ...configWithMetadata,
      name: localName !== null ? localName : configWithMetadata.name,
      description:
        localDescription !== null
          ? localDescription
          : configWithMetadata.description,
    };
  }

  return {
    ...baseConfig,
    name: localName !== null ? localName : baseConfig.name,
    description:
      localDescription !== null ? localDescription : baseConfig.description,
  };
};

const getBackendConfig = (node: Node | null): BackendNodeConfig => {
  const nodeConfig = node?.data?.config || {};

  return {
    rules: nodeConfig?.rules,
    ruleTemplate: 'hasDescription',
    fieldName: nodeConfig?.fieldName || 'tier',
    fieldValue: nodeConfig?.fieldValue || 'Tier.Tier1',
    qualityBands: nodeConfig?.qualityBands || DEFAULT_QUALITY_BANDS,
    fieldsToCheck: nodeConfig?.fieldsToCheck || ['columns.description'],
    approvalThreshold: nodeConfig?.approvalThreshold || 1,
    rejectionThreshold: nodeConfig?.rejectionThreshold || 1,
  };
};

export const NodeConfigSidebar: React.FC<NodeConfigSidebarProps> = ({
  node,
  isOpen,
  onClose,
  onSave,
  workflowDefinition,
  workflowMetadata,
  onWorkflowMetadataUpdate,
  triggerFieldsConfig,
  hasGitSinkNode = false,
}) => {
  const {
    allowFullStartNodeConfiguration,
    allowStartNodeFilterScheduleAndBatchEdit,
    allowScheduledTrigger,
    canSave,
    isNoOp,
  } = useWorkflowModeContext();
  const { t } = useTranslation();
  const isIncidentWorkflow = isIncidentSettingsWorkflow(workflowDefinition);
  const [isUpdating, setIsUpdating] = useState(false);
  const [backendConfig, setBackendConfig] = useState(() =>
    getBackendConfig(node)
  );

  const [localName, setLocalName] = useState<string | null>(null);
  const [localDescription, setLocalDescription] = useState<string | null>(null);
  const [localConfig, setLocalConfig] = useState<NodeConfig | null>(null);

  const config = useMemo(() => {
    if (isStartNode(node) && node) {
      return computeStartNodeConfig(
        node,
        workflowDefinition,
        workflowMetadata,
        localName,
        localDescription
      );
    }

    return node
      ? getInitialNodeConfig(node, workflowDefinition, null)
      : getInitialNodeConfig({} as Node, workflowDefinition, null);
  }, [node, workflowDefinition, workflowMetadata, localName, localDescription]);

  // A Git sink workflow's trigger keeps only the entity types the sink syncs, whichever order the
  // trigger and the sink were configured in.
  const effectiveConfig = useMemo(() => {
    const currentConfig = localConfig || config;

    return hasGitSinkNode && isStartNode(node)
      ? getGitSinkTriggerNodeConfig(currentConfig)
      : currentConfig;
  }, [localConfig, config, hasGitSinkNode, node]);

  const [customPropertyFields, setCustomPropertyFields] = useState<string[]>(
    []
  );

  useEffect(() => {
    const assets = effectiveConfig.dataAssets ?? [];
    if (assets.length === 0) {
      setCustomPropertyFields([]);

      return;
    }

    Promise.all(assets.map((asset) => getCustomPropertiesByEntityType(asset)))
      .then((results) => {
        const names = [
          ...new Set(results.flat().map((p) => withExtensionPrefix(p.name))),
        ];
        setCustomPropertyFields(names);
      })
      .catch(() => setCustomPropertyFields([]));
  }, [effectiveConfig.dataAssets]);

  // Offer the fields relevant to the workflow's selected entity types: the common fields plus each
  // selected entity's own trigger fields (e.g. `columns` for a table) and its custom properties.
  const availableExcludeFields = useMemo(() => {
    const assets = effectiveConfig.dataAssets ?? [];
    const entitySpecificFields = assets.flatMap(
      (asset) => triggerFieldsConfig.entitySpecific[asset] ?? []
    );

    return [
      ...new Set([
        ...triggerFieldsConfig.common,
        ...entitySpecificFields,
        ...customPropertyFields,
      ]),
    ];
  }, [triggerFieldsConfig, effectiveConfig.dataAssets, customPropertyFields]);

  // The trigger-fields registry's entity types are the ones a workflow can be defined on.
  const workflowEntityTypes = useMemo(
    () =>
      getTriggerDataAssets(
        Object.keys(triggerFieldsConfig.entitySpecific),
        hasGitSinkNode
      ),
    [triggerFieldsConfig, hasGitSinkNode]
  );

  // Group entity-specific fields under their entity type below the common fields
  // (e.g. `columns` shown under `table`).
  const excludeFieldGroups = useMemo(
    () =>
      buildEntityFieldGroups(
        triggerFieldsConfig.entitySpecific,
        effectiveConfig.dataAssets ?? []
      ),
    [triggerFieldsConfig, effectiveConfig.dataAssets]
  );

  useEffect(() => {
    if (isStartNode(node)) {
      setLocalName(null);
      setLocalDescription(null);
    }
  }, [
    node?.id,
    workflowDefinition?.id,
    workflowMetadata?.displayName,
    workflowMetadata?.description,
  ]);

  const updateConfig = useCallback(
    <K extends keyof NodeConfig>(key: K, value: NodeConfig[K]) => {
      setLocalConfig((prevConfig) => {
        const base = prevConfig || effectiveConfig;

        if (key !== 'dataAssets') {
          return { ...base, [key]: value };
        }

        // Each filter is bound to the asset type it was created for.
        const assets = (value as string[]) ?? [];

        return {
          ...base,
          dataAssets: assets,
          dataAssetFilters: reconcileDataAssetFilters(
            base.dataAssetFilters,
            assets
          ),
        };
      });

      if (key === 'name') {
        setLocalName(value as string);

        return;
      }

      if (key === 'description') {
        setLocalDescription(value as string);
      }
    },
    [effectiveConfig]
  );

  const removeFromArray = useCallback(
    <K extends keyof NodeConfig>(key: K, itemToRemove: string) => {
      const currentArray = (effectiveConfig[key] as string[]) || [];
      const updatedArray = currentArray.filter((item) => item !== itemToRemove);

      setLocalConfig((prevConfig) => ({
        ...(prevConfig || effectiveConfig),
        [key]: updatedArray,
      }));
    },
    [effectiveConfig]
  );

  const addDataAssetFilter = useCallback(
    (dataAsset?: string) => {
      const existingDataAssets = new Set(
        effectiveConfig.dataAssetFilters.map(
          (df: DataAssetFilter) => df.dataAsset
        )
      );
      const availableDataAssets = effectiveConfig.dataAssets.filter(
        (asset: string) => !existingDataAssets.has(asset)
      );

      if (availableDataAssets.length === 0) {
        return;
      }

      const targetDataAsset =
        dataAsset && availableDataAssets.includes(dataAsset)
          ? dataAsset
          : availableDataAssets[0];

      const newId =
        effectiveConfig.dataAssetFilters.length > 0
          ? Math.max(
              ...effectiveConfig.dataAssetFilters.map(
                (df: DataAssetFilter) => df.id
              )
            ) + 1
          : 1;

      setLocalConfig((prevConfig) => ({
        ...(prevConfig || effectiveConfig),
        dataAssetFilters: [
          ...effectiveConfig.dataAssetFilters,
          {
            id: newId,
            dataAsset: targetDataAsset,
            filters: '',
          },
        ],
      }));
    },
    [effectiveConfig]
  );

  const updateDataAssetFilter = useCallback(
    (dataAssetId: number, value: string) => {
      const updatedFilters = effectiveConfig.dataAssetFilters.map(
        (df: DataAssetFilter) => {
          if (df.id === dataAssetId) {
            return {
              ...df,
              filters: value,
            };
          }

          return df;
        }
      );

      setLocalConfig((prevConfig) => ({
        ...(prevConfig || effectiveConfig),
        dataAssetFilters: updatedFilters,
      }));
    },
    [effectiveConfig]
  );

  const removeDataAssetFilter = useCallback(
    (filterId: number) => {
      const updatedFilters = effectiveConfig.dataAssetFilters.filter(
        (df: DataAssetFilter) => df.id !== filterId
      );

      setLocalConfig((prevConfig) => ({
        ...(prevConfig || effectiveConfig),
        dataAssetFilters: updatedFilters,
      }));
    },
    [effectiveConfig]
  );

  const handleEventTypeChange = useCallback(
    (event: { target: { value: string[] } }) => {
      const newEventTypes = event.target.value;
      updateConfig('eventType', newEventTypes);
    },
    [updateConfig]
  );

  useEffect(() => {
    setBackendConfig(getBackendConfig(node));
  }, [node?.id]);

  const updateWorkflowMetadata = useCallback(() => {
    const backendTriggerType = convertDisplayToBackendTriggerType(
      effectiveConfig.triggerType
    );

    if (onWorkflowMetadataUpdate) {
      onWorkflowMetadataUpdate({
        displayName: localName !== null ? localName : effectiveConfig.name,
        description:
          (localDescription !== null
            ? localDescription
            : effectiveConfig.description) ?? '',
        triggerType: backendTriggerType,
      });
    }
  }, [
    localName,
    localDescription,
    effectiveConfig.name,
    effectiveConfig.description,
    effectiveConfig.triggerType,
    onWorkflowMetadataUpdate,
  ]);

  const buildTriggerConfiguration = useCallback(() => {
    const isEventBased =
      effectiveConfig.triggerType === WorkflowType.EVENT_BASED;
    const isPeriodicBatch =
      effectiveConfig.triggerType === WorkflowType.PERIODIC_BATCH;

    let filterConfig = {};

    if (isEventBased) {
      // Always set filter - even when empty - so clearing the exclude filter overwrites the stale
      // value the effectiveConfig/backendConfig spread below carries over, instead of leaving the
      // old filter in place. An empty object deserializes back to "no filter".
      filterConfig = {
        filter: serializeEventBasedFilters(
          effectiveConfig.triggerFilter || '',
          effectiveConfig.dataAssets
        ),
      };
    } else if (isPeriodicBatch) {
      const periodicFilters = serializePeriodicBatchFilters(
        effectiveConfig.dataAssetFilters
      );

      if (Object.keys(periodicFilters).length > 0) {
        filterConfig = { filters: periodicFilters };
      }
    }

    const finalConfig = {
      ...effectiveConfig,
      ...backendConfig,
      ...filterConfig,
    };

    return finalConfig;
  }, [effectiveConfig, backendConfig]);

  const buildTaskConfiguration = useCallback(() => {
    return {
      ...effectiveConfig,
      ...backendConfig,
      displayName: effectiveConfig.name,
      filters: serializeDataAssetFilters(effectiveConfig.dataAssetFilters),
    };
  }, [effectiveConfig, backendConfig]);

  const handleSave = useCallback(async () => {
    if (!node) {
      return;
    }

    try {
      setIsUpdating(true);
      const isTriggerNode = isStartNode(node);

      // OSS keeps the description editable; name and trigger type are locked in the form.
      if (isTriggerNode && !isNoOp) {
        updateWorkflowMetadata();
      }

      const configToSave = isTriggerNode
        ? buildTriggerConfiguration()
        : buildTaskConfiguration();

      const configWithUserIndicators = {
        ...configToSave,
        lastSaved: new Date().toISOString(),
        userModified: true,
      };

      onSave(node.id, configWithUserIndicators);
      onClose();
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsUpdating(false);
    }
  }, [
    node,
    isNoOp,
    updateWorkflowMetadata,
    buildTriggerConfiguration,
    buildTaskConfiguration,
    onSave,
    onClose,
  ]);

  const handleCancel = useCallback(() => {
    onClose();
  }, [onClose]);

  const isWorkflowConfigValid = useMemo(
    () =>
      (isNoOp && isIncidentWorkflow) ||
      validateWorkflowConfig(effectiveConfig, isStartNode(node)),
    [effectiveConfig, node, isNoOp, isIncidentWorkflow]
  );

  const { drawerHeader } = useDrawerHeader({
    title: getNodeTitle(node),
    subtitle: t('message.workflow-start-node-drawer-subtitle'),
    onClose: handleCancel,
  });

  const { drawerFooter } = useDrawerFooter({
    secondaryButton: {
      label: t('label.cancel'),
      testId: 'cancel-workflow-button',
      onClick: handleCancel,
    },
    primaryButton: canSave
      ? {
          label: t('label.save'),
          testId: 'save-node-configuration-button',
          disabled: !isWorkflowConfigValid,
          loading: isUpdating,
          onClick: handleSave,
        }
      : undefined,
  });

  const renderFormContent = () => {
    if (!node || !isStartNode(node)) {
      return null;
    }

    return (
      <WorkflowConfigFormV1
        addDataAssetFilter={addDataAssetFilter}
        allowFullStartNodeConfiguration={allowFullStartNodeConfiguration}
        allowScheduledTrigger={allowScheduledTrigger}
        allowStartNodeFilterScheduleAndBatchEdit={
          allowStartNodeFilterScheduleAndBatchEdit
        }
        availableDataAssets={workflowEntityTypes}
        availableEventTypes={[...AVAILABLE_OPTIONS.EVENT_TYPES]}
        availableExcludeFields={availableExcludeFields}
        config={effectiveConfig}
        fieldGroups={excludeFieldGroups}
        handleEventTypeChange={handleEventTypeChange}
        removeDataAssetFilter={removeDataAssetFilter}
        removeFromArray={removeFromArray}
        showAutoAssignOwners={isIncidentWorkflow}
        updateConfig={updateConfig}
        onUpdateDataAssetFilter={updateDataAssetFilter}
      />
    );
  };

  if (!node) {
    return null;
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
      {() => (
        <>
          {drawerHeader}
          <SlideoutMenu.Content data-testid="node-config-content">
            {renderFormContent()}
          </SlideoutMenu.Content>
          {drawerFooter}
        </>
      )}
    </SlideoutMenu>
  );
};
