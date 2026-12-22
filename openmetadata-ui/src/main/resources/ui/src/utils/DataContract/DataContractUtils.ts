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
import {
  ContractAborted as ContractAbortedIcon,
  ContractFailed as ContractFailedIcon,
  ContractRunning as ContractRunningIcon,
} from '@openmetadata/ui-core-components/icons';
import { dump } from 'js-yaml';
import { isEmpty, omit } from 'lodash';
import { DateTime } from 'luxon';
import { StatusType } from '../../components/common/StatusBadge/StatusBadge.interface';
import { DataContractProcessedResultCharts } from '../../components/DataContract/ContractExecutionChart/ContractExecutionChart.interface';
import { EDataContractTab } from '../../constants/DataContract.constants';
import { EntityType } from '../../enums/entity.enum';
import { TestCaseType } from '../../enums/TestSuite.enum';
import {
  ContractExecutionStatus,
  DataContract,
} from '../../generated/entity/data/dataContract';
import {
  DataContractResult,
  SlaValidation,
} from '../../generated/entity/datacontract/dataContractResult';
import { customFormatDateTime, formatMonth } from '../date-time/DateTimeUtils';
import i18n, { t } from '../i18next/LocalUtil';
import { getDataContractVersionPath } from '../RouterUtils';

export const semanticRuleValidator = (value?: string) =>
  isEmpty(value) || value === '""' || value === '{}'
    ? t('message.field-text-is-required', { fieldText: t('label.rule') })
    : true;

export const getContractStatusLabelBasedOnFailedResult = (failed?: number) => {
  return failed === 0 ? t('label.passed') : t('label.failed');
};

/**
 * An SLA requirement nothing could evaluate is neither passed nor failed, so
 * an SLA with no evaluated requirement is reported as not evaluated.
 */
export const getSlaStatusLabel = (slaValidation: SlaValidation) => {
  const evaluated = [
    slaValidation.refreshFrequencyMet,
    slaValidation.latencyMet,
    slaValidation.availabilityMet,
  ].filter((met) => met !== undefined && met !== null);

  if (evaluated.includes(false)) {
    return t('label.failed');
  }

  return isEmpty(evaluated) ? t('label.not-evaluated') : t('label.passed');
};

export const getConstraintStatus = (
  latestContractResults: DataContractResult
) => {
  const statusArray: Record<string, string> = {};

  // Add schema validation if it exists
  if (latestContractResults.schemaValidation) {
    statusArray['schema'] = getContractStatusLabelBasedOnFailedResult(
      latestContractResults.schemaValidation.failed
    );
  }

  // Add semantics validation if it exists
  if (latestContractResults.semanticsValidation) {
    statusArray['semantic'] = getContractStatusLabelBasedOnFailedResult(
      latestContractResults.semanticsValidation.failed
    );
  }

  // Add quality validation if it exists
  if (latestContractResults.qualityValidation) {
    statusArray['quality'] = getContractStatusLabelBasedOnFailedResult(
      latestContractResults.qualityValidation.failed
    );
  }

  if (latestContractResults.slaValidation) {
    statusArray['sla'] = getSlaStatusLabel(latestContractResults.slaValidation);
  }

  return statusArray;
};

export const getContractStatusType = (status: string) => {
  switch (status?.toLowerCase()) {
    case 'passed':
    case 'success':
      return StatusType.Success;
    case 'failed':
      return StatusType.Failure;
    case 'issue':
    case 'warning':
      return StatusType.Warning;
    default:
      return StatusType.Pending;
  }
};

//  since the value will be used in a PUT call and this API accept createDataContract object. so we are eliminating
//  the fields that are not present in the createDataContract object. And restricting name to be changed since
//  there will be only one contract per entity.
export const getUpdatedContractDetails = (
  contract: DataContract,
  formValues: DataContract
) => {
  const merged: Record<string, unknown> = {
    ...contract,
    ...formValues,
    name: contract?.name ?? '',
  };

  // Convert termsOfUse from object {content, inherited} to plain string (CreateDataContract format)
  if (
    merged.termsOfUse &&
    typeof merged.termsOfUse === 'object' &&
    'content' in merged.termsOfUse
  ) {
    merged.termsOfUse = (merged.termsOfUse as { content?: string }).content;
  }

  return omit(merged, [
    'id',
    'fullyQualifiedName',
    'version',
    'updatedAt',
    'updatedBy',
    'createdAt',
    'createdBy',
    'href',
    'contractUpdates',
    'inherited',
    'testSuite',
    'deleted',
    'changeDescription',
    'latestResult',
    'incrementalChangeDescription',
  ]);
};

// An inherited contract's history belongs to the parent's contract, not this entity.
export const getContractVersionHistoryPath = (contract?: DataContract | null) =>
  contract?.inherited || !contract?.fullyQualifiedName
    ? undefined
    : getDataContractVersionPath(
        contract.fullyQualifiedName,
        String(contract.version)
      );

export const getContractYamlContent = (contract: DataContract) =>
  dump(getUpdatedContractDetails(contract, contract));

// `name` first, so every schema column still opens with `- name:` for the diff's hunk headers.
const compareContractKeys = (a: string, b: string) => {
  if (a === b) {
    return 0;
  }
  if (a === 'name') {
    return -1;
  }
  if (b === 'name') {
    return 1;
  }

  return a.localeCompare(b);
};

// Stored versions do not keep a stable key order, so the version diff sorts keys to compare
// like with like instead of reporting reordered blocks as removed and re-added.
export const getContractDiffYamlContent = (contract: DataContract) =>
  dump(getUpdatedContractDetails(contract, contract), {
    sortKeys: compareContractKeys,
  });

export const downloadContractYamlFile = (contract: DataContract) => {
  const data = getContractYamlContent(contract);
  const element = document.createElement('a');
  const file = new Blob([data], { type: 'text/plain' });
  element.textContent = 'download-file';
  element.href = URL.createObjectURL(file);
  element.download = `${contract.name}.yaml`;
  document.body.appendChild(element);
  element.click();

  URL.revokeObjectURL(element.href);
  document.body.removeChild(element);
};

export const downloadContractAsODCSYaml = (
  yamlContent: string,
  contractName: string
) => {
  const element = document.createElement('a');
  const file = new Blob([yamlContent], { type: 'application/yaml' });
  element.textContent = 'download-file';
  element.href = URL.createObjectURL(file);
  element.download = `${contractName}.odcs.yaml`;
  document.body.appendChild(element);
  element.click();

  URL.revokeObjectURL(element.href);
  document.body.removeChild(element);
};

export const getDataContractStatusIcon = (status: ContractExecutionStatus) => {
  switch (status) {
    case ContractExecutionStatus.Failed:
      return ContractFailedIcon;

    case ContractExecutionStatus.Aborted:
      return ContractAbortedIcon;

    case ContractExecutionStatus.Running:
      return ContractRunningIcon;

    default:
      return null;
  }
};

export const ContractTestTypeLabelMap = {
  [TestCaseType.all]: i18n.t('label.all'),
  [TestCaseType.table]: i18n.t('label.table'),
  [TestCaseType.column]: i18n.t('label.column'),
};

export const getContractTabLabel = (tabKey: EDataContractTab): string => {
  switch (tabKey) {
    case EDataContractTab.TERMS_OF_SERVICE:
      return i18n.t('label.terms-of-service');
    case EDataContractTab.SCHEMA:
      return i18n.t('label.schema');
    case EDataContractTab.SEMANTICS:
      return i18n.t('label.semantic-plural');
    case EDataContractTab.QUALITY:
      return i18n.t('label.quality');
    case EDataContractTab.SECURITY:
      return i18n.t('label.security');
    case EDataContractTab.SLA:
      return i18n.t('label.sla');

    default:
      return i18n.t('label.contract-detail-plural');
  }
};

export const processContractExecutionData = (
  executionData: DataContractResult[]
): DataContractProcessedResultCharts[] => {
  return executionData.map((item, index) => {
    // Add a unique identifier to distinguish items with same timestamp
    const uniqueName = `${item.timestamp}_${index}`;
    const status = item.contractExecutionStatus;

    return {
      name: uniqueName, // Use unique identifier for positioning
      displayTimestamp: item.timestamp, // Keep original timestamp for display
      value: 1, // Always 1 for the bar height
      status: status, // Store status for color determination
      failed: status === ContractExecutionStatus.Failed ? 1 : 0,
      success: status === ContractExecutionStatus.Success ? 1 : 0,
      aborted: status === ContractExecutionStatus.Aborted ? 1 : 0,
      running: status === ContractExecutionStatus.Running ? 1 : 0,
      data: item,
    };
  });
};

// Generate tick positions for month labels
export const generateMonthTickPositions = (
  processedData: DataContractProcessedResultCharts[]
) => {
  const uniqueMonths = new Set();
  const tickPositions: string[] = [];

  for (const item of processedData) {
    // Group runs in the same timezone `formatMonth` renders in (luxon's default
    // zone, i.e. the browser's local zone) so tick selection and the month name
    // painted on each tick agree, even for runs near a UTC month boundary.
    const monthKey = DateTime.fromMillis(item.displayTimestamp).toFormat(
      'yyyy-MM'
    );
    if (!uniqueMonths.has(monthKey)) {
      uniqueMonths.add(monthKey);
      // Use the first occurrence of each month as the tick position
      tickPositions.push(item.name); // Use the unique name for the tick
    }
  }

  return tickPositions;
};

// Extract timestamp from the unique name (format: timestamp_index)
const contractExecutionTimestamp = (value: string) =>
  Number(value.split('_')[0]);

// Format tick value for month display
export const formatContractExecutionTick = (value: string) =>
  formatMonth(contractExecutionTimestamp(value));

const CONTRACT_EXECUTION_DAY_TICK_FORMAT = 'MMM d';

// Format tick value for day display
export const formatContractExecutionDayTick = (value: string) =>
  customFormatDateTime(
    contractExecutionTimestamp(value),
    CONTRACT_EXECUTION_DAY_TICK_FORMAT
  );

// Utility function to convert string to options array for Ant Design Select
export const generateSelectOptionsFromString = (
  arrayItems: string[]
): Array<{ label: string; value: string }> => {
  return arrayItems.map((value) => ({
    label: t(`label.${value}`),
    value: value, // Use the string value as the actual value (hour, day, week, etc.)
  }));
};

export const getDataContractTabByEntity = (entityType: EntityType) => {
  switch (entityType) {
    case EntityType.TABLE:
      return [
        EDataContractTab.CONTRACT_DETAIL,
        EDataContractTab.TERMS_OF_SERVICE,
        EDataContractTab.SCHEMA,
        EDataContractTab.SEMANTICS,
        EDataContractTab.SECURITY,
        EDataContractTab.QUALITY,
        EDataContractTab.SLA,
      ];
    case EntityType.TOPIC:
    case EntityType.API_ENDPOINT:
    case EntityType.DASHBOARD_DATA_MODEL:
      return [
        EDataContractTab.CONTRACT_DETAIL,
        EDataContractTab.TERMS_OF_SERVICE,
        EDataContractTab.SCHEMA,
        EDataContractTab.SEMANTICS,
        EDataContractTab.SECURITY,
        EDataContractTab.SLA,
      ];
    case EntityType.DATA_PRODUCT:
    default:
      return [
        EDataContractTab.CONTRACT_DETAIL,
        EDataContractTab.TERMS_OF_SERVICE,
        EDataContractTab.SEMANTICS,
        EDataContractTab.SECURITY,
        EDataContractTab.SLA,
      ];
  }
};
