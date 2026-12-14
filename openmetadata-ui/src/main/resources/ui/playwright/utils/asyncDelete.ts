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

import { expect, Page } from '@playwright/test';
import {
  cleanupWebSocketMock,
  getWebSocketMock,
  setupWebSocketMock,
} from './websocket';

// Re-export WebSocket utilities for convenience
export {
  cleanupWebSocketMock as clearMockedWebSocket,
  setupWebSocketMock as setupMockedWebSocket,
};

/**
 * Entity types for async delete API routes
 */
export type AsyncDeleteEntityType = 'glossaries' | 'glossaryTerms';

/**
 * WebSocket delete event status
 */
export type DeleteEventStatus = 'COMPLETED' | 'FAILED';

/**
 * WebSocket delete event payload
 */
export interface DeleteWebSocketEvent {
  jobId: string;
  status: DeleteEventStatus;
  entityName: string;
  error?: string | null;
}

/**
 * Emits a delete entity WebSocket event.
 */
export const emitDeleteWebSocketEvent = (event: DeleteWebSocketEvent) => {
  getWebSocketMock().emit('deleteEntityChannel', event);
};

/**
 * Emits a COMPLETED delete WebSocket event.
 */
export const emitDeleteSuccess = (jobId: string, entityName: string) => {
  emitDeleteWebSocketEvent({
    jobId,
    status: 'COMPLETED',
    entityName,
    error: null,
  });
};

/**
 * Removes the async delete API mock.
 */
export const unmockDeleteApi = async (
  page: Page,
  entityType: AsyncDeleteEntityType
) => {
  await page.unroute(`**/api/v1/${entityType}/async/**`);
};

/**
 * Opens the delete confirmation modal via the manage button.
 */
export const openDeleteModal = async (page: Page) => {
  await page.click('[data-testid="manage-button"]');
  await page
    .locator('[data-testid="delete-button"]')
    .waitFor({ state: 'visible' });
  await page.click('[data-testid="delete-button"]');

  await expect(page.getByTestId('delete-modal')).toBeVisible();
};
