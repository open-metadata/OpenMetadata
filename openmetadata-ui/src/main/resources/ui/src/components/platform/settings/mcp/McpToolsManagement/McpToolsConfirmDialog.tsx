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
  Badge,
  Box,
  Button,
  Dialog,
  Modal,
  ModalOverlay,
  Typography,
} from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import { MCPToolStatus } from '../../../../../generated/api/mcp/mcpToolStatus';

export interface McpToolsConfirmDialogProps {
  isOpen: boolean;
  isSaving: boolean;
  pendingChanges: MCPToolStatus[];
  /** The read-only mode this save switches to, or undefined when it keeps the saved mode. */
  readOnlyModeChange?: boolean;
  onClose: () => void;
  onConfirm: () => void;
}

const McpToolsConfirmDialog = ({
  isOpen,
  isSaving,
  pendingChanges,
  readOnlyModeChange,
  onClose,
  onConfirm,
}: McpToolsConfirmDialogProps) => {
  const { t } = useTranslation();

  return (
    <ModalOverlay
      isDismissable={!isSaving}
      isOpen={isOpen}
      onOpenChange={(open) => !open && onClose()}>
      <Modal>
        <Dialog
          data-testid="mcp-tools-confirm-modal"
          dividers="scroll"
          onClose={onClose}>
          <Dialog.Header title={t('message.are-you-sure')} />
          <Dialog.Content>
            <Box direction="col" gap={3}>
              <Typography color="secondary" size="text-sm">
                {t('message.confirm-mcp-tools-save-description')}
              </Typography>
              <Box direction="col" gap={2}>
                {readOnlyModeChange !== undefined && (
                  <Box
                    align="center"
                    data-testid="mcp-tools-confirm-read-only-mode"
                    justify="between">
                    <Typography size="text-sm" weight="semibold">
                      {t('label.read-only-mode')}
                    </Typography>
                    <Badge
                      color={readOnlyModeChange ? 'warning' : 'gray'}
                      size="sm"
                      type="pill-color">
                      {readOnlyModeChange
                        ? t('label.enabled')
                        : t('label.disabled')}
                    </Badge>
                  </Box>
                )}
                {pendingChanges.map((tool) => (
                  <Box align="center" justify="between" key={tool.name}>
                    <Typography size="text-sm" weight="medium">
                      {tool.title}
                    </Typography>
                    <Badge
                      color={tool.enabled ? 'success' : 'error'}
                      size="sm"
                      type="pill-color">
                      {tool.enabled ? t('label.enabled') : t('label.disabled')}
                    </Badge>
                  </Box>
                ))}
              </Box>
            </Box>
          </Dialog.Content>
          <Dialog.Footer>
            <Button
              color="secondary"
              data-testid="mcp-tools-confirm-cancel"
              isDisabled={isSaving}
              onClick={onClose}>
              {t('label.cancel')}
            </Button>
            <Button
              color="primary"
              data-testid="mcp-tools-confirm-save"
              isDisabled={isSaving}
              isLoading={isSaving}
              onClick={onConfirm}>
              {t('label.confirm')}
            </Button>
          </Dialog.Footer>
        </Dialog>
      </Modal>
    </ModalOverlay>
  );
};

export default McpToolsConfirmDialog;
