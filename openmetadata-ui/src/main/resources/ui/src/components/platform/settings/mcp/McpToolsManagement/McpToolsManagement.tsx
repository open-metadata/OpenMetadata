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
  Box,
  Button,
  Card,
  Typography,
} from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ClientErrors } from '../../../../../enums/Axios.enum';
import { MCPToolPolicy } from '../../../../../generated/api/mcp/mcpToolPolicy';
import { MCPToolStatus } from '../../../../../generated/api/mcp/mcpToolStatus';
import {
  getMcpToolPolicyState,
  McpToolPolicyState,
  updateMcpToolPolicy,
  Versioned,
} from '../../../../../rest/mcpConfigAPI';
import {
  showErrorToast,
  showSuccessToast,
} from '../../../../../utils/ToastUtils';
import Loader from '../../../../common/Loader/Loader';
import McpToolRow from './McpToolRow';
import McpToolsConfirmDialog from './McpToolsConfirmDialog';
import { EMPTY_TOOL_POLICY } from './McpToolsManagement.constants';
import { McpToolPreset } from './McpToolsManagement.types';
import {
  applyToolPreset,
  deriveMcpToolPolicy,
  getPendingToolChanges,
  getReadOnlyModeChange,
  mergePendingToolChanges,
} from './McpToolsManagement.utils';

export interface McpToolsManagementProps {
  disabled?: boolean;
  isManaged?: boolean;
  offeredTools?: string[];
  onFieldFocus?: (fieldName: string) => void;
}

const McpToolsManagement = ({
  disabled = false,
  isManaged = false,
  offeredTools,
  onFieldFocus,
}: McpToolsManagementProps) => {
  const { t } = useTranslation();
  const offeredToolsKey = useMemo(
    () => JSON.stringify(offeredTools ?? []),
    [offeredTools]
  );
  const [tools, setTools] = useState<MCPToolStatus[]>([]);
  const [savedTools, setSavedTools] = useState<MCPToolStatus[]>([]);
  const [savedPolicy, setSavedPolicy] =
    useState<MCPToolPolicy>(EMPTY_TOOL_POLICY);
  const [loadingState, setLoadingState] = useState<Record<string, boolean>>({
    fetchError: false,
    hasFetched: false,
    isFetching: true,
    isSaving: false,
  });
  const [isConfirmOpen, setIsConfirmOpen] = useState<boolean>(false);
  // Tool-policy ETag of the saved state on screen, echoed on save as If-Match.
  const policyVersion = useRef<string>();
  const savedToolsRef = useRef<MCPToolStatus[]>([]);
  // Only the most recent load may update the screen, so a slower earlier response cannot replace
  // newer state and its version.
  const latestLoadId = useRef(0);

  const applySavedState = useCallback(
    ({ policy, statuses, version }: McpToolPolicyState) => {
      savedToolsRef.current = statuses;
      policyVersion.current = version;
      setSavedTools(statuses);
      setSavedPolicy(policy);
    },
    []
  );

  const applyFetchedState = useCallback(
    (state: McpToolPolicyState) => {
      const previousSaved = savedToolsRef.current;
      applySavedState(state);
      setTools((draftTools) =>
        mergePendingToolChanges(state.statuses, draftTools, previousSaved)
      );
    },
    [applySavedState]
  );

  const fetchTools = useCallback(async () => {
    setLoadingState((prev) => ({
      ...prev,
      fetchError: false,
      isFetching: true,
    }));
    const loadId = ++latestLoadId.current;
    try {
      const state = await getMcpToolPolicyState();
      if (loadId !== latestLoadId.current) {
        return;
      }
      applyFetchedState(state);
      setLoadingState((prev) => ({
        ...prev,
        fetchError: false,
        hasFetched: true,
        isFetching: false,
      }));
    } catch (error) {
      if (loadId !== latestLoadId.current) {
        return;
      }
      setLoadingState((prev) => ({
        ...prev,
        fetchError: true,
        hasFetched: false,
        isFetching: false,
      }));
      showErrorToast(error as AxiosError);
    }
  }, [applyFetchedState]);

  useEffect(() => {
    void fetchTools();
  }, [fetchTools, offeredToolsKey]);

  const pendingChanges = useMemo(
    () => getPendingToolChanges(tools, savedTools),
    [savedTools, tools]
  );

  const draftPolicy = useMemo(
    () => deriveMcpToolPolicy(tools, savedPolicy.disabledTools),
    [savedPolicy.disabledTools, tools]
  );

  const readOnlyModeChange = getReadOnlyModeChange(
    pendingChanges,
    draftPolicy,
    Boolean(savedPolicy.readOnly)
  );

  const refreshAfterSave = useCallback(
    async (saved: Versioned<MCPToolPolicy>) => {
      const loadId = ++latestLoadId.current;
      let refreshed: McpToolPolicyState | undefined;
      try {
        refreshed = await getMcpToolPolicyState();
      } catch {
        refreshed = undefined;
      }
      if (loadId !== latestLoadId.current) {
        return;
      }
      setLoadingState((prev) => ({
        ...prev,
        fetchError: false,
        hasFetched: true,
        isFetching: false,
      }));
      applySavedState(
        refreshed ?? {
          policy: saved.data,
          statuses: tools,
          version: saved.version,
        }
      );
      if (refreshed) {
        setTools(refreshed.statuses);
      }
    },
    [applySavedState, tools]
  );

  const handleSaveError = useCallback(
    async (error: AxiosError) => {
      if (error?.response?.status === ClientErrors.PRECONDITION_FAILED) {
        showErrorToast(t('message.mcp-settings-changed-by-another-user'));
        await fetchTools();
      } else {
        showErrorToast(error);
      }
    },
    [fetchTools, t]
  );

  const handleConfirmSave = useCallback(async () => {
    setLoadingState((prev) => ({ ...prev, isSaving: true }));
    try {
      const saved = await updateMcpToolPolicy(
        draftPolicy,
        policyVersion.current
      );
      setIsConfirmOpen(false);
      await refreshAfterSave(saved);
      showSuccessToast(
        t('message.entity-saved-successfully', {
          entity: t('label.tool-plural'),
        })
      );
    } catch (error) {
      setIsConfirmOpen(false);
      await handleSaveError(error as AxiosError);
    } finally {
      setLoadingState((prev) => ({ ...prev, isSaving: false }));
    }
  }, [draftPolicy, handleSaveError, refreshAfterSave, t]);

  const handleToolToggle = useCallback(
    (toolName: string, enabled: boolean) => {
      onFieldFocus?.('disabledTools');
      setTools((currentTools) =>
        currentTools.map((tool) =>
          tool.name === toolName ? { ...tool, enabled } : tool
        )
      );
    },
    [onFieldFocus]
  );

  const handlePreset = useCallback(
    (preset: McpToolPreset) => {
      onFieldFocus?.(preset === 'readOnly' ? 'readOnly' : 'disabledTools');
      setTools((currentTools) => applyToolPreset(currentTools, preset));
    },
    [onFieldFocus]
  );

  const closeConfirmDialog = useCallback(() => {
    if (!loadingState.isSaving) {
      setIsConfirmOpen(false);
    }
  }, [loadingState.isSaving]);

  const isActionDisabled =
    disabled || isManaged || loadingState.isSaving || !loadingState.hasFetched;

  return (
    <Card data-testid="mcp-tools-management" variant="outlined">
      <Card.Header
        extra={
          <Box className="tw:flex-wrap tw:justify-end" gap={2}>
            <Button
              color="secondary"
              data-testid="mcp-tools-enable-all"
              isDisabled={isActionDisabled}
              size="sm"
              onClick={() => handlePreset('all')}>
              {t('label.enable-all')}
            </Button>
            <Button
              color="secondary"
              data-testid="mcp-tools-read-only"
              isDisabled={isActionDisabled}
              size="sm"
              onClick={() => handlePreset('readOnly')}>
              {t('label.read-only')}
            </Button>
            <Button
              color="secondary"
              data-testid="mcp-tools-disable-all"
              isDisabled={isActionDisabled}
              size="sm"
              onClick={() => handlePreset('none')}>
              {t('label.disable-all')}
            </Button>
            <Button
              color="primary"
              data-testid="mcp-tools-save"
              isDisabled={isActionDisabled || pendingChanges.length === 0}
              size="sm"
              onClick={() => setIsConfirmOpen(true)}>
              {t('label.save')}
            </Button>
          </Box>
        }
        subtitle={t('message.mcp-tools-management-description')}
        title={t('label.tool-plural')}
      />
      <Card.Content>
        {loadingState.fetchError ? (
          <Box direction="col" gap={3}>
            <Typography role="alert">
              {t('message.mcp-tools-load-error')}
            </Typography>
            <Box align="start">
              <Button
                color="secondary"
                data-testid="mcp-tools-retry"
                onClick={() => void fetchTools()}>
                {t('label.retry')}
              </Button>
            </Box>
          </Box>
        ) : null}
        {!loadingState.fetchError && loadingState.isFetching && <Loader />}
        {!loadingState.fetchError && !loadingState.isFetching && (
          <div className="tw:divide-y tw:divide-secondary">
            {tools.map((tool) => (
              <McpToolRow
                isDisabled={isActionDisabled}
                key={tool.name}
                tool={tool}
                onToggle={handleToolToggle}
              />
            ))}
          </div>
        )}
      </Card.Content>

      <McpToolsConfirmDialog
        isOpen={isConfirmOpen}
        isSaving={loadingState.isSaving}
        pendingChanges={pendingChanges}
        readOnlyModeChange={readOnlyModeChange}
        onClose={closeConfirmDialog}
        onConfirm={() => void handleConfirmSave()}
      />
    </Card>
  );
};

export default McpToolsManagement;
