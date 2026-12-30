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

import { useCallback, useEffect, useMemo, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import {
  Type,
  WorkflowDefinition,
} from '../generated/governance/workflows/workflowDefinition';
import workflowClassBase from '../utils/WorkflowClassBase';
import { isIncidentSettingsWorkflow } from '../utils/WorkflowConfigUtils';

export type WorkflowMode = 'view' | 'edit';

export interface WorkflowEditPermissions {
  canEdit: boolean;
  canDelete: boolean;
}

// Tests and embedders that render the builder outside its page get the pre-RBAC behaviour;
// WorkflowBuilder always passes the user's real permissions.
const UNRESTRICTED_EDIT_PERMISSIONS: WorkflowEditPermissions = {
  canEdit: true,
  canDelete: true,
};

const shouldShowRunButton = (
  workflowDefinition?: WorkflowDefinition
): boolean => {
  if (!workflowDefinition) {
    return false;
  }

  const trigger = workflowDefinition.trigger;
  const isTriggerObject =
    typeof trigger === 'object' && trigger !== null && !Array.isArray(trigger);

  if (!isTriggerObject) {
    return false;
  }

  const triggerType = trigger.type;
  const isPeriodicBatchEntity = triggerType === Type.PeriodicBatchEntity;

  const scheduleTimeline = trigger.config?.schedule?.scheduleTimeline;
  const cronExpression = trigger.config?.schedule?.cronExpression;

  const isOnDemand =
    scheduleTimeline === 'None' &&
    (cronExpression === '' || cronExpression === undefined);

  return isPeriodicBatchEntity && isOnDemand;
};

const getIsNoOpTrigger = (workflowDefinition?: WorkflowDefinition): boolean => {
  const trigger = workflowDefinition?.trigger;
  const isTriggerObject =
    typeof trigger === 'object' && trigger !== null && !Array.isArray(trigger);
  const triggerType = isTriggerObject ? trigger.type : undefined;

  return triggerType === Type.NoOp;
};

const getWorkflowEditingState = (
  mode: WorkflowMode,
  workflowDefinition?: WorkflowDefinition
) => {
  const isViewMode = mode === 'view';
  const isEditMode = mode === 'edit';
  const isNoOpTrigger = getIsNoOpTrigger(workflowDefinition);
  const editEnabled = isEditMode && !isNoOpTrigger;
  const viewEnabled = isViewMode && !isNoOpTrigger;
  const hasIncidentSettings = isIncidentSettingsWorkflow(workflowDefinition);
  const settingsEditEnabled = isEditMode && hasIncidentSettings;

  return {
    isViewMode,
    isEditMode,
    isNoOpTrigger,
    editEnabled,
    viewEnabled,
    canSave: editEnabled || settingsEditEnabled,
    showEditButton: viewEnabled || (isViewMode && hasIncidentSettings),
  };
};

const getPermittedEditingState = (
  requestedMode: WorkflowMode,
  { canEdit, canDelete }: WorkflowEditPermissions,
  workflowDefinition?: WorkflowDefinition
) => {
  // A user without Edit stays in view mode even when the URL asks for ?mode=edit.
  const mode = canEdit ? requestedMode : 'view';
  const state = getWorkflowEditingState(mode, workflowDefinition);

  return {
    ...state,
    mode,
    canRun: state.isViewMode && canEdit,
    canDeleteInView: state.viewEnabled && canDelete,
    showEditButton: state.showEditButton && canEdit,
  };
};

export interface UseWorkflowModeReturn {
  mode: WorkflowMode;
  isViewMode: boolean;
  isEditMode: boolean;
  isNoOp: boolean;
  enterEditMode: () => void;
  enterViewMode: () => void;
  toggleMode: () => void;
  canEdit: boolean;
  canSave: boolean;
  canDelete: boolean;
  canDragNodes: boolean;
  canDragNodesInViewMode: boolean;
  canAccessSidebar: boolean;
  showEditButton: boolean;
  showSaveButton: boolean;
  showCancelButton: boolean;
  showTestButton: boolean;
  showDeleteButton: boolean;
  showRunButton: boolean;
  isFormDisabled: boolean;
  isInputDisabled: boolean;
  isDropdownDisabled: boolean;
  allowStructuralGraphEdits: boolean;
  showWorkflowNodePalette: boolean;
  allowFullStartNodeConfiguration: boolean;
  allowStartNodeFilterScheduleAndBatchEdit: boolean;
  allowScheduledTrigger: boolean;
}

export const useWorkflowMode = (
  workflowFqn?: string,
  workflowDefinition?: WorkflowDefinition,
  editPermissions: WorkflowEditPermissions = UNRESTRICTED_EDIT_PERMISSIONS
): UseWorkflowModeReturn => {
  const [searchParams, setSearchParams] = useSearchParams();
  const [internalMode, setInternalMode] = useState<WorkflowMode>('view');
  const { canEdit, canDelete } = editPermissions;

  const initialMode = useMemo((): WorkflowMode => {
    const urlMode = searchParams.get('mode') as WorkflowMode;

    if (urlMode === 'edit' || urlMode === 'view') {
      return urlMode;
    }

    if (!workflowFqn) {
      return 'edit';
    }

    return 'view';
  }, [searchParams, workflowFqn]);

  useEffect(() => {
    setInternalMode(initialMode);
  }, [initialMode]);

  const enterEditMode = useCallback(() => {
    // Without Edit the derived mode stays 'view', so keep ?mode=edit out of the URL too.
    if (canEdit) {
      setInternalMode('edit');
      setSearchParams((prev) => {
        const newParams = new URLSearchParams(prev);
        newParams.set('mode', 'edit');

        return newParams;
      });
    }
  }, [canEdit, setSearchParams]);

  const enterViewMode = useCallback(() => {
    setInternalMode('view');

    setSearchParams((prev) => {
      const newParams = new URLSearchParams(prev);
      newParams.set('mode', 'view');

      return newParams;
    });
  }, [setSearchParams]);

  const toggleMode = useCallback(() => {
    if (internalMode === 'view') {
      enterEditMode();
    } else {
      enterViewMode();
    }
  }, [internalMode, enterEditMode, enterViewMode]);

  const derivedStates = useMemo(() => {
    const {
      mode,
      isViewMode,
      isEditMode,
      isNoOpTrigger,
      editEnabled,
      canRun,
      canDeleteInView,
      canSave,
      showEditButton,
    } = getPermittedEditingState(
      internalMode,
      { canEdit, canDelete },
      workflowDefinition
    );
    const caps = workflowClassBase.getCapabilities(workflowDefinition);
    const structural = caps.allowStructuralGraphEdits;

    const deleteEnabled = canDeleteInView && caps.allowDeleteWorkflow;

    return {
      mode,
      isViewMode,
      isEditMode,
      isNoOp: isNoOpTrigger,

      canEdit: editEnabled,
      canSave,
      canDelete: deleteEnabled,
      canDragNodes: editEnabled && structural,
      canDragNodesInViewMode: isViewMode && caps.allowViewModeDrag,
      canAccessSidebar: isEditMode,
      allowStructuralGraphEdits: structural && editEnabled,
      showWorkflowNodePalette: caps.showWorkflowNodePalette && !isNoOpTrigger,
      allowFullStartNodeConfiguration: caps.allowFullStartNodeConfiguration,
      allowStartNodeFilterScheduleAndBatchEdit:
        caps.allowStartNodeFilterScheduleAndBatchEdit,
      allowScheduledTrigger: caps.allowScheduledTrigger,

      showEditButton,
      showSaveButton: canSave,
      showCancelButton: canSave,
      showTestButton: editEnabled,
      showDeleteButton: deleteEnabled,
      showRunButton:
        canRun && !!workflowFqn && shouldShowRunButton(workflowDefinition),

      isFormDisabled: !editEnabled,
      isInputDisabled: !editEnabled,
      isDropdownDisabled: !editEnabled,
    };
  }, [internalMode, workflowFqn, workflowDefinition, canEdit, canDelete]);

  return {
    ...derivedStates,
    enterEditMode,
    enterViewMode,
    toggleMode,
  };
};
