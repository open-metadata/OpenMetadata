/*
 *  Copyright 2024 Collate.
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

import { Tabs } from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import classNames from 'classnames';
import { compare, Operation } from 'fast-json-patch';
import { get } from 'lodash';
import React, {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { Navigate } from 'react-router-dom';
import { Edge, Node, ReactFlowProvider } from 'reactflow';
import DeleteModal from '../../../components/common/DeleteModal/DeleteModal';
import PermissionPlaceholder from '../../../components/common/EmptyPlaceholder/PermissionPlaceholder';
import SomethingWentWrongPlaceholder from '../../../components/common/EmptyPlaceholder/SomethingWentWrongPlaceholder';
import HeaderBreadcrumb from '../../../components/common/HeaderBreadcrumb/HeaderBreadcrumb.component';
import { getGlossaryHomeCrumb } from '../../../components/common/HeaderBreadcrumb/HeaderBreadcrumb.utils';
import Loader from '../../../components/common/Loader/Loader';
import TitleBreadcrumb from '../../../components/common/TitleBreadcrumb/TitleBreadcrumb.component';
import { UnsavedChangesModal } from '../../../components/Modals/UnsavedChangesModal/UnsavedChangesModal.component';
import PageLayoutV1 from '../../../components/PageLayoutV1/PageLayoutV1';
import { ConnectionConditionModal } from '../../../components/WorkflowDefinitions/WorkflowBuilder/ConnectionConditionModal';
import { NodeFormSidebar } from '../../../components/WorkflowDefinitions/WorkflowBuilder/NodeFormSidebar';
import { WorkflowCanvas } from '../../../components/WorkflowDefinitions/WorkflowBuilder/WorkflowCanvas';
import { WorkflowExecutionHistory } from '../../../components/WorkflowDefinitions/WorkflowBuilder/WorkflowExecutionHistory';
import { WorkflowHeader } from '../../../components/WorkflowDefinitions/WorkflowBuilder/WorkflowHeader';
import WorkflowSidebar from '../../../components/WorkflowDefinitions/WorkflowBuilder/WorkflowSidebar';
import type { WorkflowBuilderTab } from '../../../constants/WorkflowBuilder.constants';
import {
  getWorkflowBuilderTabs,
  tabTestIds,
} from '../../../constants/WorkflowBuilder.constants';
import { usePermissionProvider } from '../../../context/PermissionProvider/PermissionProvider';
import {
  useWorkflowModeContext,
  WorkflowModeProvider,
} from '../../../contexts/WorkflowModeContext';
import { ClientErrors } from '../../../enums/Axios.enum';
import { ResourceEntity } from '../../../enums/permissions.enum';
import { Operation as PermissionOperation } from '../../../generated/entity/policies/policy';
import { NodeType } from '../../../generated/governance/workflows/elements/nodeType';
import { ApprovalMode } from '../../../generated/governance/workflows/elements/triggers/eventBasedEntityTrigger';
import { WorkflowDefinition } from '../../../generated/governance/workflows/workflowDefinition';
import { useAuth } from '../../../hooks/authHooks';
import { useIsAiMode } from '../../../hooks/useAppMode';
import { useEntityPermissions } from '../../../hooks/useEntityPermissions/useEntityPermissions';
import { useFqn } from '../../../hooks/useFqn';
import { useWorkflowActions } from '../../../hooks/useWorkflowActions';
import { useWorkflowHistory } from '../../../hooks/useWorkflowHistory';
import {
  useWorkflowLogic,
  UseWorkflowLogicReturn,
} from '../../../hooks/useWorkflowLogic';
import { useWorkflowNavigationBlock } from '../../../hooks/useWorkflowNavigationBlock';
import {
  getWorkflowTriggerFields,
  WorkflowTriggerFieldsConfig,
} from '../../../rest/metadataTypeAPI';
import {
  patchWorkflowDefinition,
  resumeWorkflow,
  suspendWorkflow,
  triggerWorkflow,
} from '../../../rest/workflowDefinitionsAPI';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { checkPermission } from '../../../utils/PermissionsUtils';
import { showErrorToast, showSuccessToast } from '../../../utils/ToastUtils';
import workflowClassBase from '../../../utils/WorkflowClassBase';
import { isGitSinkNode } from '../../../utils/WorkflowConfigUtils';
import { applyFlowchartLayout } from '../../../utils/WorkflowLayout';
import { getWorkflowDefinitionsListPath } from '../../../utils/WorkflowRouterUtils';

interface WorkflowBuilderInternalProps {
  workflowLogic: UseWorkflowLogicReturn;
  workflowFqn?: string;
  /** Renders the tabs and their panels without the page layout, breadcrumb and title header. */
  embedded?: boolean;
  /** Called after the workflow is saved, so a host page can reload what it shows. */
  onSaved?: () => void;
}

// The approval mode chosen on the start node in this session, else the one the workflow was saved
// with.
const isEnforceApproval = (
  startNode: Node | null,
  workflowDefinition?: WorkflowDefinition | null
) =>
  (startNode?.data?.approvalMode ??
    get(workflowDefinition, 'trigger.config.approvalMode')) ===
  ApprovalMode.Enforce;

interface WorkflowBuilderLoadErrorProps {
  breadcrumb: React.ReactNode;
  embedded: boolean;
  error: AxiosError;
  onReload: () => void;
}

const WorkflowBuilderLoadError: React.FC<WorkflowBuilderLoadErrorProps> = ({
  breadcrumb,
  embedded,
  error,
  onReload,
}) => {
  const { t } = useTranslation();
  const isAiMode = useIsAiMode();
  const placeholder = (
    <div className="tw:relative tw:flex-1 tw:min-h-0">
      {error.response?.status === ClientErrors.FORBIDDEN ? (
        <PermissionPlaceholder
          permissionValue={t('label.view-entity', {
            entity: t('label.workflow'),
          })}
        />
      ) : (
        <SomethingWentWrongPlaceholder
          title={t('server.entity-fetch-error', {
            entity: t('label.workflow'),
          })}
          onReload={onReload}
        />
      )}
    </div>
  );

  if (embedded) {
    return placeholder;
  }

  return (
    <PageLayoutV1
      fullHeight
      pageTitle={t('label.workflow-plural')}
      variant={isAiMode ? 'compact' : 'default'}>
      <div className="tw:flex tw:flex-1 tw:min-h-0 tw:flex-col">
        <div className="tw:mb-4">{breadcrumb}</div>
        {placeholder}
      </div>
    </PageLayoutV1>
  );
};

const WorkflowBuilderInternal: React.FC<WorkflowBuilderInternalProps> = ({
  workflowLogic,
  workflowFqn,
  embedded = false,
  onSaved,
}) => {
  const { t } = useTranslation();
  const isAiMode = useIsAiMode();
  const {
    canAccessSidebar,
    canDragNodes,
    canDragNodesInViewMode,
    enterViewMode,
    isEditMode,
    showWorkflowNodePalette,
  } = useWorkflowModeContext();

  const {
    edges,
    editingEdge,
    focusedConnection,
    isConfigSidebarOpen,
    isConnectionModalOpen,
    isDragging,
    loading,
    modalPosition,
    nodes,
    onConnect,
    onDragEnter,
    onDragLeave,
    onDragOver,
    onDrop,
    onEdgesChange,
    onNodesChange,
    pendingConnection,
    selectedNode,
    setEdges,
    setNodes,
    setWorkflowDefinition,
    workflowDefinition,
    workflowMetadata,
    isNodeDragEnabled,
    loadError,
    reloadWorkflow,
  } = workflowLogic;

  const syncWithStore = workflowLogic.syncWithStore;
  const { canRedo, canUndo, redo, saveState, undo } = useWorkflowHistory();
  const workflowBuilderTabs = useMemo(() => getWorkflowBuilderTabs(t), [t]);

  const sourceNode = useMemo(() => {
    if (!pendingConnection) {
      return null;
    }

    return nodes.find((n: Node) => n.id === pendingConnection.source) || null;
  }, [nodes, pendingConnection]);

  const sourceNodeLabel = useMemo(() => {
    return sourceNode?.data?.label || 'Unknown';
  }, [sourceNode]);

  const targetNodeLabel = useMemo(() => {
    if (!pendingConnection) {
      return '';
    }

    return (
      nodes.find((n: Node) => n.id === pendingConnection.target)?.data?.label ||
      'Unknown'
    );
  }, [nodes, pendingConnection]);

  const startEventNode = useMemo(() => {
    return (
      nodes.find(
        (n: Node) =>
          n.type === NodeType.StartEvent ||
          n.data?.subType === NodeType.StartEvent
      ) || null
    );
  }, [nodes]);

  const startEventDataAssets = useMemo(() => {
    return startEventNode?.data?.dataAssets || [];
  }, [startEventNode]);

  const isEnforceMode = isEnforceApproval(startEventNode, workflowDefinition);

  const startEventTriggerType = useMemo(() => {
    return startEventNode?.data?.triggerType || '';
  }, [startEventNode]);

  const hasGitSinkNode = useMemo(() => nodes.some(isGitSinkNode), [nodes]);

  const [isUndoRedoInProgress, setIsUndoRedoInProgress] = useState(false);
  const [isRunLoading, setIsRunLoading] = useState(false);
  const [showDeleteModal, setShowDeleteModal] = useState(false);
  const [isDeleting, setIsDeleting] = useState(false);
  const [activeTab, setActiveTab] = useState<WorkflowBuilderTab>(
    workflowBuilderTabs[0].value as WorkflowBuilderTab
  );
  const [savedStateOnEdit, setSavedStateOnEdit] = useState<{
    edges: Edge[];
    nodes: Node[];
  } | null>(null);
  const [hasNodeConfigSaved, setHasNodeConfigSaved] = useState(false);

  // The workflow trigger-fields registry is a static, entity-agnostic config. Fetch it once at the
  // page level and pass it down so opening the start node's config panel triggers no per-open
  // request.
  const [triggerFieldsConfig, setTriggerFieldsConfig] =
    useState<WorkflowTriggerFieldsConfig>({ common: [], entitySpecific: {} });

  useEffect(() => {
    getWorkflowTriggerFields()
      .then(setTriggerFieldsConfig)
      .catch((error) => showErrorToast(error as AxiosError));
  }, []);

  const handleUndo = () => {
    const previousState = undo();
    if (previousState) {
      setIsUndoRedoInProgress(true);
      setNodes(previousState.nodes);
      setEdges(previousState.edges);
      setTimeout(() => setIsUndoRedoInProgress(false), 100);
    }
  };

  const handleRedo = () => {
    const nextState = redo();
    if (nextState) {
      setIsUndoRedoInProgress(true);
      setNodes(nextState.nodes);
      setEdges(nextState.edges);
      setTimeout(() => setIsUndoRedoInProgress(false), 100);
    }
  };

  const handleRearrange = () => {
    if (nodes.length === 0) {
      return;
    }
    saveState(nodes, edges, 'Before Rearrange');
    const { edges: layoutedEdges, nodes: layoutedNodes } = applyFlowchartLayout(
      nodes,
      edges
    );
    setNodes(layoutedNodes);
    setEdges(layoutedEdges);
    saveState(layoutedNodes, layoutedEdges, 'Rearrange Workflow');
  };

  const prevNodesRef = useRef(nodes);
  const prevEdgesRef = useRef(edges);
  const initialLoadRef = useRef(true);

  useEffect(() => {
    if (initialLoadRef.current) {
      initialLoadRef.current = false;

      return;
    }

    if (isUndoRedoInProgress) {
      prevNodesRef.current = nodes;
      prevEdgesRef.current = edges;

      return;
    }

    if (prevNodesRef.current === nodes && prevEdgesRef.current === edges) {
      return;
    }

    const timer = setTimeout(() => {
      if (!isUndoRedoInProgress && (nodes.length > 0 || edges.length > 0)) {
        saveState(nodes, edges, 'Workflow State Changed');
      }
    }, 500);

    prevNodesRef.current = nodes;
    prevEdgesRef.current = edges;

    return () => clearTimeout(timer);
  }, [nodes, edges, saveState, isUndoRedoInProgress]);

  const isNodeDragEnabledWrapper = useCallback(
    (nodeType: string) => isNodeDragEnabled(nodeType as NodeType),
    [isNodeDragEnabled]
  );

  const workflowActions = useWorkflowActions({
    ...workflowLogic,
    isNodeDragEnabled: isNodeDragEnabledWrapper,
    syncWithStore,
    workflowMetadata: workflowLogic.workflowMetadata ?? null,
  });

  const {
    handleConfigSidebarClose,
    handleConnectionCancel,
    handleConnectionSave,
    handleEdgeClick,
    handleEdgeDelete: originalHandleEdgeDelete,
    handleNodeClick,
    handleNodeConfigSave: originalHandleNodeConfigSave,
    handleSaveWorkflow,
    handleTestWorkflow,
    handleWorkflowMetadataUpdate,
    performDeleteWorkflow,
  } = workflowActions;

  const handleEdgeDelete = useCallback(
    (edgeId: string) => {
      saveState(nodes, edges, 'Before Edge Delete');
      originalHandleEdgeDelete(edgeId);
    },
    [saveState, nodes, edges, originalHandleEdgeDelete]
  );

  const handleNodeConfigSave = (
    nodeId: string,
    config: Record<string, unknown>
  ) => {
    saveState(nodes, edges, 'Before Node Configuration Update');
    originalHandleNodeConfigSave(nodeId, config);
    setHasNodeConfigSaved(true);
  };

  const handleShowDeleteModal = useCallback(() => {
    setShowDeleteModal(true);
  }, []);

  const handleDeleteModalCancel = useCallback(() => {
    setShowDeleteModal(false);
  }, []);

  const handleDeleteWorkflowFromModal = useCallback(async () => {
    try {
      setIsDeleting(true);
      await performDeleteWorkflow();
    } finally {
      setIsDeleting(false);
      setShowDeleteModal(false);
    }
  }, [performDeleteWorkflow]);

  const isSuspended = Boolean(workflowDefinition?.suspended);

  const handleToggleSuspend = useCallback(async () => {
    if (!workflowDefinition) {
      return;
    }

    try {
      await (isSuspended ? resumeWorkflow : suspendWorkflow)(
        workflowDefinition.name
      );
      setWorkflowDefinition({ ...workflowDefinition, suspended: !isSuspended });
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  }, [workflowDefinition, isSuspended, setWorkflowDefinition]);

  const handleRunWorkflow = useCallback(async () => {
    const workflowFqn = workflowMetadata?.name;
    if (!workflowFqn) {
      showErrorToast(t('message.workflow-fqn-required'));

      return;
    }

    try {
      setIsRunLoading(true);
      await triggerWorkflow(workflowFqn);
      showSuccessToast(t('message.workflow-triggered-successfully'));
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsRunLoading(false);
    }
  }, [workflowMetadata?.name, t]);

  useEffect(() => {
    if (loading) {
      return;
    }

    if (isEditMode && !savedStateOnEdit) {
      setSavedStateOnEdit({
        edges: [...edges],
        nodes: [...nodes],
      });
    } else if (!isEditMode && savedStateOnEdit) {
      setSavedStateOnEdit(null);
    }
  }, [isEditMode, savedStateOnEdit, loading]);

  const navBlockEnabled = isEditMode && hasNodeConfigSaved;

  const handleRevertAndCancel = useCallback(() => {
    if (savedStateOnEdit) {
      setNodes(savedStateOnEdit.nodes);
      setEdges(savedStateOnEdit.edges);
      setSavedStateOnEdit(null);
    }
    setHasNodeConfigSaved(false);
    enterViewMode();
  }, [savedStateOnEdit, setNodes, setEdges, enterViewMode]);

  const handleSaveWorkflowWithSnapshot =
    useCallback(async (): Promise<boolean> => {
      const success = await handleSaveWorkflow();
      if (success) {
        setHasNodeConfigSaved(false);
        onSaved?.();
      }

      return success;
    }, [handleSaveWorkflow, onSaved]);

  const handleUpdateDisplayName = useCallback(
    async (newDisplayName: string) => {
      try {
        if (!workflowDefinition?.id) {
          showErrorToast(t('message.workflow-id-required'));

          return;
        }

        const updatedWorkflowDefinition = {
          ...workflowDefinition,
          displayName: newDisplayName,
        };

        const jsonPatch: Operation[] = compare(
          workflowDefinition,
          updatedWorkflowDefinition
        );

        const response = await patchWorkflowDefinition(
          workflowDefinition.id,
          jsonPatch
        );

        handleWorkflowMetadataUpdate({
          description: workflowMetadata?.description || '',
          displayName: response.displayName || newDisplayName,
        });
        workflowLogic.setWorkflowDefinition(response);
        syncWithStore();

        showSuccessToast(
          t('server.update-entity-success', {
            entity: t('label.display-name'),
          })
        );
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    },
    [
      workflowDefinition,
      workflowMetadata?.description,
      handleWorkflowMetadataUpdate,
      syncWithStore,
    ]
  );

  const navigationBlock = useWorkflowNavigationBlock({
    enabled: navBlockEnabled,
    onSaveWorkflow: handleSaveWorkflowWithSnapshot,
  });

  const workflowDisplayName =
    workflowMetadata?.displayName || 'Workflow Builder';
  const workflowName = workflowMetadata?.name;

  // AI-mode breadcrumb: rendered inside the PageLayout.PageHeader gradient header.
  const breadcrumb = useMemo(
    () => (
      <HeaderBreadcrumb
        noMargin
        items={[
          getGlossaryHomeCrumb(t),
          {
            label: t('label.workflow-plural'),
            href: getWorkflowDefinitionsListPath(),
          },
          { label: workflowDisplayName },
        ]}
        showHome={false}
      />
    ),
    [workflowDisplayName, t]
  );

  // Classic-mode breadcrumb: the legacy TitleBreadcrumb shown above the header.
  const breadcrumbs = useMemo(
    () => [
      {
        activeTitle: false,
        name: t('label.workflow-plural'),
        url: getWorkflowDefinitionsListPath(),
      },
    ],
    [t]
  );

  if (loading) {
    return <Loader />;
  }

  if (loadError) {
    return (
      <WorkflowBuilderLoadError
        breadcrumb={
          isAiMode ? breadcrumb : <TitleBreadcrumb titleLinks={breadcrumbs} />
        }
        embedded={embedded}
        error={loadError}
        onReload={reloadWorkflow}
      />
    );
  }

  const sidebarClassName = classNames(
    'tw:absolute tw:top-8.5 tw:left-5 tw:bottom-5 tw:w-72 tw:z-10',
    'tw:flex tw:flex-col tw:min-h-0',
    'tw:rounded-lg tw:bg-canvas tw:border tw:border-border-secondary tw:shadow-sm',
    'tw:overflow-y-auto tw:transition-opacity tw:duration-300',
    {
      'tw:opacity-30': focusedConnection || isConnectionModalOpen,
    }
  );

  const isCanvasTabActive = activeTab === workflowBuilderTabs[0].value;

  const getCanvasNodeDragEnabled = () => {
    if (canDragNodes) {
      return isNodeDragEnabledWrapper;
    }

    return canDragNodesInViewMode ? () => true : () => false;
  };

  const getSidebarNodeDragEnabled = () =>
    isEditMode && showWorkflowNodePalette
      ? isNodeDragEnabledWrapper
      : () => false;

  const renderTitleBreadcrumb = () =>
    isAiMode ? null : (
      <div className="tw:mb-4 tw:shrink-0">
        <TitleBreadcrumb titleLinks={breadcrumbs} />
      </div>
    );

  const renderConnectionOverlay = () =>
    isConnectionModalOpen ? (
      <div className="tw:fixed tw:inset-0 tw:bg-overlay/50 tw:z-9999" />
    ) : null;

  const renderTabPanel = () =>
    isCanvasTabActive ? (
      <div className="tw:flex-1 tw:min-h-0 tw:flex tw:flex-col tw:overflow-hidden">
        <WorkflowCanvas
          canRedo={canRedo}
          canUndo={canUndo}
          edges={edges}
          focusedConnection={focusedConnection}
          isConnectionModalOpen={isConnectionModalOpen}
          isDragging={isDragging}
          isNodeDragEnabled={getCanvasNodeDragEnabled()}
          nodes={nodes}
          pendingConnection={pendingConnection}
          onConnect={onConnect}
          onDragEnter={onDragEnter}
          onDragLeave={onDragLeave}
          onDragOver={onDragOver}
          onDrop={onDrop}
          onEdgeClick={handleEdgeClick}
          onEdgeDelete={handleEdgeDelete}
          onEdgesChange={onEdgesChange}
          onNodeClick={handleNodeClick}
          onNodesChange={onNodesChange}
          onRearrange={handleRearrange}
          onRedo={handleRedo}
          onUndo={handleUndo}
        />
      </div>
    ) : (
      <div className="tw:flex-1 tw:min-h-0 tw:flex tw:flex-col tw:overflow-hidden">
        <WorkflowExecutionHistory workflowFqn={workflowFqn} />
      </div>
    );

  const renderSidebar = () =>
    isCanvasTabActive && canAccessSidebar && showWorkflowNodePalette ? (
      <div className={sidebarClassName}>
        <WorkflowSidebar isNodeDragEnabled={getSidebarNodeDragEnabled()} />
      </div>
    ) : null;

  const renderOverlays = () => (
    <>
      <NodeFormSidebar
        currentWorkflowConfig={{
          dataAssets: startEventDataAssets,
          triggerType: startEventTriggerType,
        }}
        hasGitSinkNode={hasGitSinkNode}
        isEnforceMode={isEnforceMode}
        isOpen={isConfigSidebarOpen}
        node={selectedNode}
        setEdges={setEdges}
        setNodes={setNodes}
        triggerFieldsConfig={triggerFieldsConfig}
        workflowDefinition={workflowDefinition || undefined}
        workflowMetadata={workflowMetadata || undefined}
        onClose={handleConfigSidebarClose}
        onSave={handleNodeConfigSave}
        onWorkflowMetadataUpdate={handleWorkflowMetadataUpdate}
        onWorkflowUpdate={workflowLogic.setWorkflowDefinition}
      />
      <ConnectionConditionModal
        connection={pendingConnection}
        initialConditions={editingEdge?.data?.conditions || null}
        isOpen={isConnectionModalOpen}
        position={modalPosition}
        sourceNode={sourceNode}
        sourceNodeLabel={sourceNodeLabel}
        targetNodeLabel={targetNodeLabel}
        onCancel={handleConnectionCancel}
        onSave={handleConnectionSave}
      />

      <UnsavedChangesModal
        description={t('message.unsaved-changes-warning')}
        discardText={t('label.discard')}
        loading={navigationBlock.isSaveLoading}
        open={navigationBlock.showModal}
        saveText={t('label.save')}
        title={t('message.discard-your-changes')}
        onCancel={navigationBlock.onCancel}
        onDiscard={navigationBlock.onDiscard}
        onSave={navigationBlock.onSave}
      />

      <DeleteModal
        entityTitle={workflowMetadata?.displayName || ''}
        isDeleting={isDeleting}
        message={t('message.delete-entity-message', {
          entity: workflowMetadata?.displayName || '',
        })}
        open={showDeleteModal}
        onCancel={handleDeleteModalCancel}
        onDelete={handleDeleteWorkflowFromModal}
      />
    </>
  );

  const builderTabs = (
    <Tabs
      data-testid="workflow-execution-tabs"
      selectedKey={activeTab}
      onSelectionChange={(key) => setActiveTab(key as WorkflowBuilderTab)}>
      <Tabs.List
        items={workflowBuilderTabs}
        size="sm"
        type="underline"
        variant="card">
        {(tab) => (
          <Tabs.Item
            data-testid={tabTestIds[tab.id as WorkflowBuilderTab]}
            id={tab.id}
            label={tab.label}
          />
        )}
      </Tabs.List>
    </Tabs>
  );

  const tabContent = (
    <div className="tw:relative tw:flex tw:flex-1 tw:min-h-0 tw:flex-col tw:pt-4">
      {renderTabPanel()}
      {renderSidebar()}
    </div>
  );

  // The host page carries the title and its own delete, so only the workflow's controls stay.
  const renderEmbedded = () => (
    <div
      className="tw:relative tw:flex tw:flex-1 tw:min-h-0 tw:flex-col"
      data-testid="embedded-workflow-builder">
      {renderConnectionOverlay()}
      <div className="tw:flex tw:items-center tw:justify-between tw:gap-3">
        {builderTabs}
        <WorkflowHeader
          handleRevertAndCancel={handleRevertAndCancel}
          handleRunWorkflow={handleRunWorkflow}
          handleSaveWorkflow={handleSaveWorkflowWithSnapshot}
          handleTestWorkflow={handleTestWorkflow}
          isRunLoading={isRunLoading}
          title={workflowDisplayName}
          variant="actions"
          workflowName={workflowName}
        />
      </div>
      {tabContent}
      {renderOverlays()}
    </div>
  );

  const renderPage = () => (
    <PageLayoutV1
      fullHeight
      mainContainerClassName="workflow-builder-layout"
      pageTitle={
        getEntityName(workflowDefinition ?? undefined) ||
        t('label.workflow-plural')
      }
      variant={isAiMode ? 'compact' : 'default'}>
      {renderConnectionOverlay()}

      <div
        className={classNames(
          'tw:flex tw:flex-1 tw:min-h-0 tw:flex-col tw:overflow-hidden',
          { 'tw:bg-secondary': !isAiMode }
        )}>
        {renderTitleBreadcrumb()}
        <div className="tw:shrink-0">
          <WorkflowHeader
            breadcrumb={isAiMode ? breadcrumb : undefined}
            editorLink={workflowClassBase.getWorkflowEditorLink(
              workflowDefinition
            )}
            handleDeleteWorkflow={handleShowDeleteModal}
            handleRevertAndCancel={handleRevertAndCancel}
            handleRunWorkflow={handleRunWorkflow}
            handleSaveWorkflow={handleSaveWorkflowWithSnapshot}
            handleTestWorkflow={handleTestWorkflow}
            handleToggleSuspend={handleToggleSuspend}
            isAiMode={isAiMode}
            isRunLoading={isRunLoading}
            isSuspended={isSuspended}
            title={workflowDisplayName}
            workflowName={workflowName}
            onUpdateDisplayName={handleUpdateDisplayName}
          />
        </div>
        <div className="tw:mt-3">{builderTabs}</div>
        {tabContent}
      </div>

      {renderOverlays()}
    </PageLayoutV1>
  );

  return embedded ? renderEmbedded() : renderPage();
};

type WorkflowBuilderWrapperProps = Pick<
  WorkflowBuilderInternalProps,
  'workflowFqn' | 'embedded' | 'onSaved'
>;

const WorkflowBuilderWrapper: React.FC<WorkflowBuilderWrapperProps> = ({
  workflowFqn,
  embedded,
  onSaved,
}) => {
  const workflowLogic = useWorkflowLogic({ fqn: workflowFqn });
  const { workflowDefinition } = workflowLogic;
  const { isAdminUser } = useAuth();
  const { canEditAll, canDelete } = useEntityPermissions(
    ResourceEntity.WORKFLOW_DEFINITION,
    workflowFqn ?? '',
    { enabled: Boolean(workflowFqn) }
  );
  // Admins skip the deny-all default the lookup returns while it loads, so their controls
  // don't flicker in. An unsaved workflow (no FQN) already passed WorkflowBuilder's Create check.
  const editPermissions = {
    canEdit: Boolean(isAdminUser) || !workflowFqn || canEditAll,
    canDelete: Boolean(isAdminUser) || canDelete,
  };

  return (
    <WorkflowModeProvider
      editPermissions={editPermissions}
      workflowDefinition={workflowDefinition ?? undefined}
      workflowFqn={workflowFqn}>
      <WorkflowBuilderInternal
        embedded={embedded}
        workflowFqn={workflowFqn}
        workflowLogic={workflowLogic}
        onSaved={onSaved}
      />
    </WorkflowModeProvider>
  );
};

/**
 * The builder's Workflow Builder and Execution History tabs for a saved workflow, without its page,
 * for a host page that shows the workflow's title and header itself.
 */
export const EmbeddedWorkflowBuilder: React.FC<{
  workflowFqn: string;
  onSaved?: () => void;
}> = ({ workflowFqn, onSaved }) => (
  <ReactFlowProvider>
    <WorkflowBuilderWrapper
      embedded
      workflowFqn={workflowFqn}
      onSaved={onSaved}
    />
  </ReactFlowProvider>
);

const WorkflowBuilder: React.FC = () => {
  const { fqn } = useFqn();
  const { permissions, isPermissionsLoading } = usePermissionProvider();
  const isNewWorkflow = !fqn?.trim();
  const canCreateWorkflow =
    workflowClassBase.getCapabilities().allowCreateWorkflow &&
    Boolean(
      checkPermission(
        PermissionOperation.Create,
        ResourceEntity.WORKFLOW_DEFINITION,
        permissions
      )
    );

  if (isNewWorkflow && isPermissionsLoading) {
    return <Loader />;
  }

  if (isNewWorkflow && !canCreateWorkflow) {
    return <Navigate replace to={getWorkflowDefinitionsListPath()} />;
  }

  return (
    <ReactFlowProvider>
      <WorkflowBuilderWrapper workflowFqn={fqn} />
    </ReactFlowProvider>
  );
};

export default WorkflowBuilder;
