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
  Activity,
  ArrowDown,
  ArrowUp,
  BarChart01,
  BookOpen01,
  Building07,
  CheckCircle,
  ClipboardCheck,
  Clock,
  Code01,
  CpuChip01,
  Cube01,
  Database01,
  DollarBag,
  File02,
  File06,
  FileCode01,
  GitBranch01,
  Globe01,
  Hash02,
  Hourglass01,
  Key01,
  LayersThree01,
  Lock01,
  Map01,
  MarkerPin01,
  MessageTextSquare01,
  MlModel,
  RefreshCw01,
  Rocket02,
  Server01,
  Settings01,
  Shield01,
  Sparkle,
  Stars01,
  SwitchHorizontal01,
  Table,
  Tag01,
  Terminal,
  User01,
  Users01,
  Zap,
} from '@openmetadata/ui-core-components/icons';
import { AI_REGISTRY_ASSETS } from '../../../constants/aiRegistry.constants';
import { ROUTES } from '../../../constants/constants';
import type { RegistryAssetType } from '../../../rest/aiRegistryAPI';
import { classifyApplication } from './RegistryBrowse.utils';

import { getEntityStatusBadgeConfig } from '../../../utils/EntityStatusUtils';

// One colour per kind of information, so a field looks the same on every asset type.
const TONES = {
  blue: 'tw:bg-utility-blue-50 tw:text-utility-blue-700',
  purple: 'tw:bg-utility-purple-50 tw:text-utility-purple-700',
  indigo: 'tw:bg-utility-indigo-50 tw:text-utility-indigo-700',
  orange: 'tw:bg-utility-orange-50 tw:text-utility-orange-700',
  yellow: 'tw:bg-utility-yellow-50 tw:text-utility-yellow-700',
  green: 'tw:bg-utility-green-50 tw:text-utility-green-700',
  brand: 'tw:bg-utility-brand-50 tw:text-utility-brand-700',
  fuchsia: 'tw:bg-utility-fuchsia-50 tw:text-utility-fuchsia-700',
  pink: 'tw:bg-utility-pink-50 tw:text-utility-pink-700',
  gray: 'tw:bg-tertiary tw:text-fg-tertiary',
};

export const REGISTRY_TYPE_STYLES = {
  aiApplication: {
    icon: CpuChip01,
    className: 'tw:bg-utility-brand-50 tw:text-utility-brand-600',
    badgeColor: 'brand',
  },
  agent: {
    icon: Sparkle,
    className: 'tw:bg-utility-orange-50 tw:text-utility-orange-700',
    badgeColor: 'orange',
  },
  llmModel: {
    icon: MlModel,
    className: TONES.purple,
    badgeColor: 'purple',
  },
  mcpServer: {
    icon: Server01,
    className: 'tw:bg-utility-success-50 tw:text-utility-success-700',
    badgeColor: 'success',
  },
  promptTemplate: {
    icon: MessageTextSquare01,
    className: TONES.purple,
    badgeColor: 'purple',
  },
  aiSkill: {
    icon: Stars01,
    className: 'tw:bg-utility-pink-50 tw:text-utility-pink-700',
    badgeColor: 'pink',
  },
} satisfies Record<
  RegistryAssetType | 'agent',
  { icon: typeof CpuChip01; className: string; badgeColor: BadgeColors }
>;

// Classic shows Home > AI Registry above the header; AI mode puts the registry
// icon crumb inside the header instead.
export const registryBreadcrumbItems = (isAiMode: boolean, title: string) =>
  isAiMode
    ? [
        {
          label: null,
          ariaLabel: title,
          icon: CpuChip01,
          href: ROUTES.AI_REGISTRY,
        },
        { label: title },
      ]
    : [{ label: title }];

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
  if (status === 'Draft' || status === 'Unprocessed') {
    return 'gray';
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
const NEUTRAL_COLUMN = {
  header: 'tw:bg-tertiary',
  dot: 'tw:text-fg-quaternary',
};

export const REGISTRY_BOARD_COLUMNS = [
  { status: 'Unprocessed', ...NEUTRAL_COLUMN },
  { status: 'Draft', ...NEUTRAL_COLUMN },
  {
    status: 'In Review',
    header: 'tw:bg-warning-primary',
    dot: 'tw:text-fg-warning-secondary',
  },
  {
    status: 'Registered',
    header: 'tw:bg-brand-primary',
    dot: 'tw:text-fg-brand-secondary',
  },
  {
    status: 'Approved',
    header: 'tw:bg-success-primary',
    dot: 'tw:text-fg-success-secondary',
  },
  {
    status: 'Rejected',
    header: 'tw:bg-error-primary',
    dot: 'tw:text-fg-error-secondary',
  },
  { status: 'Unregistered', ...NEUTRAL_COLUMN },
];
export const REGISTRY_STAGE_LABELS: Record<string, string> = {
  Development: 'label.development',
  Testing: 'label.testing',
  Staging: 'label.staging',
  Production: 'label.production',
  Unauthorized: 'label.unauthorized',
};
export const REGISTRY_RISK_LEVELS: Record<
  string,
  { labelKey: string; color: BadgeColors }
> = {
  Low: { labelKey: 'label.low', color: 'success' },
  Medium: { labelKey: 'label.medium', color: 'warning' },
  High: { labelKey: 'label.high', color: 'error' },
  Critical: { labelKey: 'label.critical', color: 'error' },
};
export const REGISTRY_NEUTRAL_COLUMN = NEUTRAL_COLUMN;
export const REGISTRY_ALERT_VALUES = new Set([
  'High',
  'Critical',
  'Unauthorized',
]);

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

export const REGISTRY_TABLE_STYLES = {
  tile: 'tw:size-7',
  icon: 'tw:size-4',
  name: 'tw:text-sm',
};

type FieldStyle = { icon: typeof CpuChip01; className: string };
const style = (icon: FieldStyle['icon'], tone: keyof typeof TONES) => ({
  icon,
  className: TONES[tone],
});

export const REGISTRY_FIELD_FALLBACK_STYLE = style(Hash02, 'gray');

// Keyed by row label.
export const REGISTRY_FIELD_STYLES: Record<string, FieldStyle> = {
  'label.application-type': style(CpuChip01, 'blue'),
  'label.framework': style(LayersThree01, 'indigo'),
  'label.last-run': style(Clock, 'orange'),
  'label.source-code': style(GitBranch01, 'fuchsia'),
  'label.deployment': style(Globe01, 'green'),
  'label.documentation': style(BookOpen01, 'pink'),
  'label.test-suite-plural': style(ClipboardCheck, 'green'),
  'label.prompt-templates': REGISTRY_TYPE_STYLES.promptTemplate,
  'label.mcp-servers': REGISTRY_TYPE_STYLES.mcpServer,
  'label.tool-plural': REGISTRY_TYPE_STYLES.aiSkill,
  'label.knowledge-base-plural': style(BookOpen01, 'brand'),
  'label.data-sources': style(Database01, 'yellow'),
  'label.upstream': REGISTRY_TYPE_STYLES.aiApplication,
  'label.downstream': REGISTRY_TYPE_STYLES.aiApplication,
  'label.model-type': style(MlModel, 'purple'),
  'label.base-model': style(Cube01, 'indigo'),
  'label.provider': style(Building07, 'orange'),
  'label.provider-model-id': style(Hash02, 'yellow'),
  'label.version': style(Tag01, 'yellow'),
  'label.llm-service': style(Server01, 'purple'),
  'label.capabilities': style(Zap, 'purple'),
  'label.deployment-type': style(Rocket02, 'green'),
  'label.region': style(MarkerPin01, 'blue'),
  'label.availability-zone-plural': style(Map01, 'green'),
  'label.endpoint': style(Globe01, 'brand'),
  'label.input-cost-per-1k-tokens': style(ArrowDown, 'blue'),
  'label.output-cost-per-1k-tokens': style(ArrowUp, 'purple'),
  'label.estimated-tokens-per-month': style(BarChart01, 'indigo'),
  'label.estimated-cost-per-month': style(DollarBag, 'green'),
  'label.server-type': style(Server01, 'blue'),
  'label.template-type': style(MessageTextSquare01, 'blue'),
  'label.transport-type': style(SwitchHorizontal01, 'indigo'),
  'label.protocol-version': style(FileCode01, 'yellow'),
  'label.server-name': style(Terminal, 'green'),
  'label.repository': style(GitBranch01, 'fuchsia'),
  'label.timeout': style(Hourglass01, 'orange'),
  'label.retry-plural': style(RefreshCw01, 'brand'),
  'label.access': style(Key01, 'green'),
  'label.sensitivity': style(Shield01, 'pink'),
  'label.call-plural': style(Activity, 'indigo'),
  'label.success-rate': style(CheckCircle, 'green'),
  'label.user-plural': style(Users01, 'blue'),
  'label.average-response-time': style(Clock, 'orange'),
  'label.p95-response-time': style(Hourglass01, 'yellow'),
  'label.run-plural': style(Activity, 'indigo'),
  'label.duration': style(Clock, 'orange'),
  'label.token-plural': style(Hash02, 'indigo'),
  'label.cost': style(DollarBag, 'green'),
  'label.personal-data-pii': style(Shield01, 'pink'),
  'label.slowest-5-percent-p95': style(Hourglass01, 'yellow'),
  'label.slowest-1-percent-p99': style(Hourglass01, 'yellow'),
  'label.total-cost': style(DollarBag, 'green'),
  'label.answer-relevancy': style(MessageTextSquare01, 'blue'),
  'label.context-precision': style(LayersThree01, 'indigo'),
  'label.faithfulness': style(BookOpen01, 'green'),
  'label.hallucination-rate': style(Zap, 'orange'),
  'label.pii-leakage-rate': style(User01, 'brand'),
  'label.harmful-content-rate': style(Shield01, 'pink'),
  'label.prompt-injection-attempt-plural': style(Terminal, 'fuchsia'),
  'label.blocked-request-plural': style(Lock01, 'purple'),
  'label.parent': REGISTRY_TYPE_STYLES.promptTemplate,
  'label.runtime': style(Terminal, 'blue'),
  'label.license': style(File06, 'orange'),
  'label.file-plural': style(File02, 'indigo'),
  'label.source-revision': style(GitBranch01, 'yellow'),
  'label.source': style(Code01, 'fuchsia'),
  'label.allowed-tools': style(Settings01, 'purple'),
  'label.data-referenced': style(Table, 'brand'),
  'label.loaded-by': REGISTRY_TYPE_STYLES.agent,
};

// Core Grid defaults to 24 fixed columns; registry panels wrap by width instead.
export const autoFill = (min: number) => ({
  gridTemplateColumns: `repeat(auto-fill, minmax(min(100%, ${min}px), 1fr))`,
});
