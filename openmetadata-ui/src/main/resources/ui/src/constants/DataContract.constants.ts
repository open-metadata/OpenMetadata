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

import type { ChartStatus } from '@openmetadata/ui-core-components/charts';
import { EntityReferenceFields } from '../enums/AdvancedSearch.enum';
import { EntityType } from '../enums/entity.enum';
import { RefreshFrequencyUnit } from '../generated/entity/data/dataContract';
import { ContractExecutionStatus } from '../generated/type/contractExecutionStatus';

export const CONTRACT_DATE_TIME_FORMAT = 'MM/dd/yyyy, h:mma';

export enum DataContractMode {
  YAML,
  UI,
}

export enum DataContractTabMode {
  ADD,
  EDIT,
  VIEW,
}

export enum EDataContractTab {
  CONTRACT_DETAIL,
  TERMS_OF_SERVICE,
  SCHEMA,
  SEMANTICS,
  SECURITY,
  QUALITY,
  SLA,
}

export const DATA_ASSET_RULE_FIELDS_NOT_TO_RENDER = [
  EntityReferenceFields.EXTENSION,
  EntityReferenceFields.OWNERS,
  EntityReferenceFields.NAME,
  EntityReferenceFields.DESCRIPTION,
  EntityReferenceFields.TIER,
  EntityReferenceFields.SERVICE,
  EntityReferenceFields.DISPLAY_NAME,
  EntityReferenceFields.DELETED,
];

export const SUPPORTED_ROW_FILTER_ENTITIES = [
  EntityType.TABLE,
  EntityType.DASHBOARD_DATA_MODEL,
];

export const SEMANTIC_TAG_OPERATORS = ['array_contains', 'array_not_contains'];

export const SLA_AVAILABILITY_TIME_FORMAT = 'HH:mm';

export enum DATA_CONTRACT_ACTION_DROPDOWN_KEY {
  CREATE = 'create',
  EDIT = 'edit',
  RUN_NOW = 'run_now',
  EXPORT = 'export',
  EXPORT_ODCS = 'export_odcs',
  IMPORT_ODCS = 'import_odcs',
  IMPORT_OPENMETADATA = 'import_openmetadata',
  DELETE = 'delete',
}

export type ContractImportFormat = 'odcs' | 'openmetadata';

export const ODCS_EXPORT_VERSIONS = [
  'v3.1.0',
  'v3.0.2',
  'v3.0.1',
  'v3.0.0',
  'v2.2.2',
  'v2.2.1',
] as const;

export type ODCSExportVersion = (typeof ODCS_EXPORT_VERSIONS)[number];

export const DEFAULT_ODCS_EXPORT_VERSION: ODCSExportVersion = 'v3.1.0';

export enum DATA_CONTRACT_SLA {
  REFRESH_FREQUENCY = 'refresh_frequency',
  MAX_LATENCY = 'max_latency',
  TIME_AVAILABILITY = 'time_availability',
  RETENTION = 'retention',
  COLUMN_NAME = 'columnName',
}

export const DATA_CONTRACT_EXECUTION_CHART_COMMON_PROPS = {
  barMaxWidth: 12,
  radius: 6,
};

export const CONTRACT_EXECUTION_CHART_HEIGHT = 240;

// Above this many runs the chart opens a zoom window on the first ones, so
// bars never get squeezed or clipped. One run a day over a month fits.
export const CONTRACT_EXECUTION_VISIBLE_RUNS = 31;

// Bar colour and tooltip name of each execution status.
export const CONTRACT_EXECUTION_CHART_STATUS: Record<
  ContractExecutionStatus,
  { status: ChartStatus; label: string }
> = {
  [ContractExecutionStatus.Success]: {
    status: 'success',
    label: 'label.success',
  },
  [ContractExecutionStatus.Failed]: { status: 'failed', label: 'label.failed' },
  [ContractExecutionStatus.Aborted]: {
    status: 'warning',
    label: 'label.aborted',
  },
  [ContractExecutionStatus.PartialSuccess]: {
    status: 'warning',
    label: 'label.partial-success',
  },
  [ContractExecutionStatus.Running]: { status: 'info', label: 'label.running' },
  // Muted, not neutral: neutral's light grey all but vanishes on the plot.
  [ContractExecutionStatus.Queued]: {
    status: 'muted',
    label: 'label.queued',
  },
};

export const MAX_LATENCY_UNITS = ['minute', 'hour', 'day'];
export const REFRESH_FREQUENCY_UNITS = [
  RefreshFrequencyUnit.Minute,
  RefreshFrequencyUnit.Hour,
  RefreshFrequencyUnit.Day,
  RefreshFrequencyUnit.Week,
  RefreshFrequencyUnit.Month,
  RefreshFrequencyUnit.Year,
];
export const RETENTION_UNITS = ['day', 'week', 'month', 'year'];

// Latest-result button tints, taken from the core Badge palette (utility-*-50 fill,
// -700 text, -200 border) so the label meets contrast in both themes. `!` beats the
// secondary core Button's own bg/text/border utilities.
export const CONTRACT_RESULT_BUTTON_CLASS: Partial<
  Record<ContractExecutionStatus, string>
> = {
  [ContractExecutionStatus.Failed]:
    'tw:bg-utility-error-50! tw:text-utility-error-700! tw:after:outline-utility-error-200!',
  [ContractExecutionStatus.Aborted]:
    'tw:bg-utility-orange-50! tw:text-utility-orange-700! tw:after:outline-utility-orange-200!',
  [ContractExecutionStatus.Running]:
    'tw:bg-utility-brand-50! tw:text-utility-brand-700! tw:after:outline-utility-brand-200!',
};

/** Bordered panel that frames each section of the data contract forms. */
export const CONTRACT_FORM_PANEL_CLASS =
  'tw:rounded-lg tw:border tw:border-subtle tw:bg-surface tw:p-5 tw:shadow-xs';

/** Section label and help text shared by the contract cards and forms. */
export const CONTRACT_SECTION_LABEL_CLASS =
  'tw:mb-2 tw:block tw:text-sm tw:font-semibold tw:text-secondary';
