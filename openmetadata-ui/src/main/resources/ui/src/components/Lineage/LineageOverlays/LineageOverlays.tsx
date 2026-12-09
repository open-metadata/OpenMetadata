/*
 *  Copyright 2026 Collate.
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
import {
  Button,
  Dialog,
  Modal,
  ModalOverlay,
  SlideoutMenu,
} from '@openmetadata/ui-core-components';
import { LoadingState } from 'Models';
import { lazy, useCallback } from 'react';
import { useTranslation } from 'react-i18next';
import { Edge, Node } from 'reactflow';
import { useShallow } from 'zustand/react/shallow';
import { AddLineage } from '../../../generated/api/lineage/addLineage';
import { EntityReference } from '../../../generated/type/entityLineage';
import { useLineageStore } from '../../../hooks/useLineageStore';
import { LineageConfig } from '../../../interface/lineage.interface';
import { SourceType } from '../../../interface/source.interface';
import { getModalBodyText } from '../../../utils/EntityLineageEdgeUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import withSuspenseFallback from '../../AppRouter/withSuspenseFallback';
import EdgeInfoDrawer from '../../Entity/EntityInfoDrawer/EdgeInfoDrawer.component';
import AddPipeLineModal from '../../Entity/EntityLineage/AppPipelineModel/AddPipeLineModal';

const EntitySummaryPanel = withSuspenseFallback(
  lazy(
    () =>
      import('../../Explore/EntitySummaryPanel/EntitySummaryPanel.component')
  )
);

// Bundles the pipeline entity selected in the AddPipeLineModal so Task 17's
// handler can decide how to persist it. There is no richer "selected edge
// info" payload upstream today - the modal only ever hands back an
// (optional) pipeline EntityReference.
export type SelectedEdgeInfo = EntityReference;

export type LineageOverlaysHandlers = {
  onConfirmDelete: () => void | Promise<void>;
  onConfirmAddEdge: (pipeline?: SelectedEdgeInfo) => void | Promise<void>;
  onEntityUpdate: (updatedEntity: SourceType) => Promise<void>;
  onCloseDrawer: () => void;
  onEdgeDetailsUpdate: (updatedEdgeDetails: AddLineage) => Promise<void>;
};

type LineageOverlaysProps = {
  handlers: LineageOverlaysHandlers;
};

type LineageDrawerOverlayProps = {
  selectedNode?: SourceType;
  selectedEdge?: Edge;
  isDrawerOpen: boolean;
  nodes: Node[];
  lineageConfig: LineageConfig;
  onCloseDrawer: () => void;
  onEdgeDetailsUpdate: (updatedEdgeDetails: AddLineage) => Promise<void>;
  onEntityUpdate: (updatedEntity: Partial<SourceType>) => void;
};

const LineageDrawerOverlay = ({
  selectedNode,
  selectedEdge,
  isDrawerOpen,
  nodes,
  lineageConfig,
  onCloseDrawer,
  onEdgeDetailsUpdate,
  onEntityUpdate,
}: LineageDrawerOverlayProps) => {
  const { t } = useTranslation();
  const { canEditLineage, closeDrawer, openAddEdgeModal, openDeleteModal } =
    useLineageStore(
      useShallow((state) => ({
        canEditLineage: state.canEditLineage,
        closeDrawer: state.closeDrawer,
        openAddEdgeModal: state.openAddEdgeModal,
        openDeleteModal: state.openDeleteModal,
      }))
    );

  if (!selectedNode && !selectedEdge) {
    return null;
  }

  const canEditEdge = canEditLineage && Boolean(selectedEdge?.data?.isEditable);
  // The drawer is modal, so it closes before the pipeline or delete dialog opens.
  const handleEditPipeline =
    canEditEdge && !selectedEdge?.data?.isColumnLineage
      ? () => {
          closeDrawer();
          openAddEdgeModal();
        }
      : undefined;
  const handleDelete = canEditEdge
    ? () => {
        closeDrawer();
        openDeleteModal();
      }
    : undefined;

  return (
    <SlideoutMenu
      isDismissable
      aria-label={
        selectedNode ? getEntityName(selectedNode) : t('label.edge-information')
      }
      className="tw:z-999"
      data-testid="lineage-entity-panel"
      dialogClassName="tw:gap-0 tw:items-stretch tw:min-h-0 tw:overflow-hidden tw:p-0 lineage-entity-panel"
      isOpen={isDrawerOpen}
      width={576}
      onOpenChange={(open) => {
        if (!open) {
          onCloseDrawer();
        }
      }}>
      {selectedNode && (
        <EntitySummaryPanel
          isSideDrawer
          downstreamDepth={lineageConfig.downstreamDepth}
          entityDetails={{ details: selectedNode }}
          handleClosePanel={onCloseDrawer}
          nodesPerLayer={lineageConfig.nodesPerLayer}
          panelPath="lineage"
          pipelineViewMode={lineageConfig.pipelineViewMode}
          upstreamDepth={lineageConfig.upstreamDepth}
          onEntityUpdate={onEntityUpdate}
        />
      )}
      {selectedEdge && (
        <EdgeInfoDrawer
          visible
          edge={selectedEdge}
          hasEditAccess={canEditLineage}
          nodes={nodes}
          onClose={onCloseDrawer}
          onDelete={handleDelete}
          onEdgeDetailsUpdate={onEdgeDetailsUpdate}
          onEditPipeline={handleEditPipeline}
        />
      )}
    </SlideoutMenu>
  );
};

type LineageDeleteModalProps = {
  showDeleteModal: boolean;
  selectedEdge?: Edge;
  deletionState: { loading: boolean; status: LoadingState };
  onClose: () => void;
  onConfirm: () => void;
};

const LineageDeleteModal = ({
  showDeleteModal,
  selectedEdge,
  deletionState,
  onClose,
  onConfirm,
}: LineageDeleteModalProps) => {
  const { t } = useTranslation();

  if (!showDeleteModal || !selectedEdge) {
    return null;
  }

  return (
    <ModalOverlay
      isDismissable={!deletionState.loading}
      isOpen={showDeleteModal}
      onOpenChange={(open) => {
        if (!open && !deletionState.loading) {
          onClose();
        }
      }}>
      <Modal>
        <Dialog data-testid="delete-edge-confirmation-modal" width={400}>
          <Dialog.Header title={t('message.remove-lineage-edge')} />
          <Dialog.Content>{getModalBodyText(selectedEdge)}</Dialog.Content>
          <Dialog.Footer>
            <Button
              color="tertiary"
              data-testid="cancel-button"
              onPress={onClose}>
              {t('label.cancel')}
            </Button>
            <Button
              color="primary"
              data-testid="confirm-button"
              isDisabled={deletionState.loading}
              isLoading={deletionState.loading}
              onPress={onConfirm}>
              {t('label.confirm')}
            </Button>
          </Dialog.Footer>
        </Dialog>
      </Modal>
    </ModalOverlay>
  );
};

export const LineageOverlays: React.FC<LineageOverlaysProps> = ({
  handlers,
}) => {
  const {
    lineageConfig,
    selectedNode,
    selectedEdge,
    setSelectedEdge,
    isDrawerOpen,
    nodes,
    showDeleteModal,
    deletionState,
    closeDeleteModal,
    showAddEdgeModal,
    closeAddEdgeModal,
    openDeleteModal,
    sceneBand,
    loading,
    status,
  } = useLineageStore(
    useShallow((state) => ({
      lineageConfig: state.lineageConfig,
      selectedNode: state.selectedNode,
      selectedEdge: state.selectedEdge,
      setSelectedEdge: state.setSelectedEdge,
      isDrawerOpen: state.isDrawerOpen,
      nodes: state.nodes,
      showDeleteModal: state.showDeleteModal,
      deletionState: state.deletionState,
      closeDeleteModal: state.closeDeleteModal,
      showAddEdgeModal: state.showAddEdgeModal,
      closeAddEdgeModal: state.closeAddEdgeModal,
      openDeleteModal: state.openDeleteModal,
      sceneBand: state.sceneBand,
      loading: state.loading,
      status: state.status,
    }))
  );

  const handleEntityUpdate = useCallback(
    (updatedEntity: Partial<SourceType>) => {
      void handlers.onEntityUpdate({
        ...selectedNode,
        ...updatedEntity,
      } as SourceType);
    },
    [handlers, selectedNode]
  );

  const handleModalCancel = useCallback(() => {
    closeAddEdgeModal();
    setSelectedEdge(undefined);
  }, [closeAddEdgeModal, setSelectedEdge]);

  const handleRemoveEdgeClick = useCallback(() => {
    openDeleteModal();
    closeAddEdgeModal();
  }, [openDeleteModal, closeAddEdgeModal]);

  const handleAddPipelineModalSave = useCallback(
    (pipelineData?: EntityReference) => {
      void handlers.onConfirmAddEdge(pipelineData);
    },
    [handlers]
  );

  const handleConfirmDelete = useCallback(() => {
    void handlers.onConfirmDelete();
  }, [handlers]);

  return (
    <>
      <LineageDrawerOverlay
        isDrawerOpen={isDrawerOpen}
        lineageConfig={lineageConfig}
        nodes={nodes}
        selectedEdge={selectedEdge}
        selectedNode={selectedNode}
        onCloseDrawer={handlers.onCloseDrawer}
        onEdgeDetailsUpdate={handlers.onEdgeDetailsUpdate}
        onEntityUpdate={handleEntityUpdate}
      />
      <LineageDeleteModal
        deletionState={deletionState}
        selectedEdge={selectedEdge}
        showDeleteModal={showDeleteModal}
        onClose={closeDeleteModal}
        onConfirm={handleConfirmDelete}
      />
      {showAddEdgeModal && (
        <AddPipeLineModal
          loading={sceneBand === undefined ? loading : status === 'waiting'}
          selectedEdge={selectedEdge}
          showAddEdgeModal={showAddEdgeModal}
          onModalCancel={handleModalCancel}
          onRemoveEdgeClick={handleRemoveEdgeClick}
          onSave={handleAddPipelineModalSave}
        />
      )}
    </>
  );
};

export default LineageOverlays;
