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

import type { BadgeColors } from '@openmetadata/ui-core-components';
import {
  Alert,
  Check,
  Clock,
  CpuChip01,
  MessageTextSquare01,
  MlModel,
  Server01,
  ShieldTick,
  Sparkle,
  Stars01,
} from '@openmetadata/ui-core-components/icons';
import { AI_REGISTRY_ASSETS } from '../../../constants/aiRegistry.constants';
import type { RegistryAssetType } from '../../../rest/aiRegistryAPI';
import { classifyApplication } from './RegistryBrowse.utils';

import { getEntityStatusBadgeConfig } from '../../../utils/EntityStatusUtils';

export const REGISTRY_TYPE_STYLES = {
  aiApplication: {
    icon: CpuChip01,
    className: 'tw:bg-utility-brand-50 tw:text-utility-brand-600',
  },
  agent: {
    icon: Sparkle,
    className: 'tw:bg-utility-orange-50 tw:text-utility-orange-700',
  },
  llmModel: {
    icon: MlModel,
    className: 'tw:bg-utility-purple-50 tw:text-utility-purple-700',
  },
  mcpServer: {
    icon: Server01,
    className: 'tw:bg-utility-success-50 tw:text-utility-success-700',
  },
  promptTemplate: {
    icon: MessageTextSquare01,
    className: 'tw:bg-utility-purple-50 tw:text-utility-purple-700',
  },
  aiSkill: {
    icon: Stars01,
    className: 'tw:bg-utility-pink-50 tw:text-utility-pink-700',
  },
} satisfies Record<
  RegistryAssetType | 'agent',
  { icon: typeof CpuChip01; className: string }
>;

export function getRegistryPresentation(
  type: RegistryAssetType,
  applicationType?: string
) {
  const agent =
    type === 'aiApplication' && classifyApplication(applicationType);
  const labelKey = agent
    ? 'label.ai-agent'
    : AI_REGISTRY_ASSETS.find((entry) => entry.entityType === type)?.labelKey ??
      'label.asset';

  return { ...REGISTRY_TYPE_STYLES[agent ? 'agent' : type], labelKey };
}

export const REGISTRY_STATUS_LABELS: Record<string, string> = {
  Registered: 'label.registered',
  Unregistered: 'label.shadow-ai',
  Approved: 'label.approved',
  Archived: 'label.archived',
  Deprecated: 'label.deprecated',
  Draft: 'label.draft',
  'In Review': 'label.in-review',
  Rejected: 'label.rejected',
  Unprocessed: 'label.unprocessed',
};
export function getRegistryStatusColor(status: string) {
  if (status === 'Unregistered') {
    return 'error';
  }
  if (status === 'In Review') {
    return 'warning';
  }

  return getEntityStatusBadgeConfig(status).color;
}
export const REGISTRY_STAGE_COLORS: Partial<Record<string, BadgeColors>> = {
  Production: 'success',
  Staging: 'blue',
  Testing: 'blue',
  Development: 'purple',
  Unauthorized: 'error',
};
export const REGISTRY_BOARD_ICONS: Record<string, typeof Check> = {
  Unregistered: Alert,
  'In Review': Clock,
  Registered: ShieldTick,
  Approved: Check,
};

export const REGISTRY_PAGE_SIZE = 25;

export const REGISTRY_ADD_OPTIONS: {
  type: RegistryAssetType | 'agent';
  labelKey: string;
}[] = [
  { type: 'agent', labelKey: 'label.ai-agent' },
  { type: 'aiApplication', labelKey: 'label.ai-application' },
  { type: 'llmModel', labelKey: 'label.llm-model' },
  { type: 'mcpServer', labelKey: 'label.mcp-server' },
  { type: 'promptTemplate', labelKey: 'label.prompt-template' },
  { type: 'aiSkill', labelKey: 'label.ai-skill' },
];

export const REGISTRY_RESULT_STYLES = {
  table: {
    tile: 'tw:size-7',
    icon: 'tw:size-4',
    name: 'tw:text-[13.5px] tw:leading-4',
    unassignedAvatar: 'tw:size-6',
    unassignedLabel: 'tw:text-[13px]',
  },
  cards: {
    tile: 'tw:size-9 tw:rounded-[10px]!',
    icon: 'tw:size-4.5',
    name: 'tw:text-sm tw:leading-[17px]',
    unassignedAvatar: 'tw:size-5',
    unassignedLabel: 'tw:text-xs',
  },
  board: {
    tile: 'tw:size-5.5 tw:rounded-md!',
    icon: 'tw:size-[13px]',
    name: 'tw:text-[12.5px] tw:leading-[15px]',
    unassignedAvatar: 'tw:size-4.5',
    unassignedLabel: 'tw:sr-only',
  },
};

export const REGISTRY_CARD_DOMAIN_CHIP =
  'tw:border-secondary! tw:border-l-utility-brand-600! tw:pl-1.5! tw:leading-[15px]! tw:[&>div]:gap-1.5';

export const REGISTRY_CARD_SHADOW =
  'tw:shadow-[0_1px_3px_--alpha(var(--tw-background-color-overlay)/10%),0_1px_2px_--alpha(var(--tw-background-color-overlay)/6%)]';

export const REGISTRY_TABLE_PILL =
  'tw:px-2.25 tw:py-0.75 tw:font-medium tw:leading-4.5';

export const REGISTRY_FILTER_TRIGGER =
  'tw:min-h-9 tw:max-w-full tw:gap-2 tw:px-2.75 tw:py-0 tw:text-[13px] tw:font-medium tw:[&_[data-text]]:px-0 tw:*:data-icon:size-3.5! ' +
  'tw:@max-[16rem]:gap-1.5 tw:@max-[16rem]:px-2 tw:@max-[16rem]:*:data-[icon=trailing]:shrink ' +
  'tw:@max-[16rem]:[&_[data-text]]:text-start tw:@max-[16rem]:[&_[data-text]]:leading-tight tw:@max-[16rem]:[&_[data-text]]:whitespace-normal';
