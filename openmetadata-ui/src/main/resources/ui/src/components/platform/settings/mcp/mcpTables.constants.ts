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
import { MUTED_TABLE_SURFACE_CLASSES } from '@openmetadata/ui-core-components';

/** `muted` inside the settings modal (ADR:2026-10-27-settings-modal-surfaces-use-the-muted-step). */
export type McpTableVariant = 'outlined' | 'muted';

export const MCP_TABLE_CARD_CLASS_NAME: Record<McpTableVariant, string> = {
  outlined: 'tw:mt-6',
  muted: `tw:mt-6 ${MUTED_TABLE_SURFACE_CLASSES}`,
};
