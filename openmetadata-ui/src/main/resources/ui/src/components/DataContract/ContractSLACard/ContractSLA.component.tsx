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
  Box,
  Divider,
  Grid,
  Tooltip,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  Inherit,
  MinusCircle,
  SuccessfulTests,
  TotalOccurrences,
  XCircle,
} from '@openmetadata/ui-core-components/icons';
import { isEmpty, lowerCase } from 'lodash';
import { Fragment, ReactNode, useCallback, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import {
  CONTRACT_CARD_HEADER_CONTAINER_CLASS,
  DATA_CONTRACT_SLA,
} from '../../../constants/DataContract.constants';
import {
  DataContract,
  RefreshFrequencyUnit,
} from '../../../generated/entity/data/dataContract';
import { Table } from '../../../generated/entity/data/table';
import {
  DataContractResult,
  RefreshedAtSource,
  SlaValidation,
} from '../../../generated/entity/datacontract/dataContractResult';
import { getContractStatusType } from '../../../utils/DataContract/DataContractUtils';
import {
  ContractDiffStatus,
  ContractListDiffEntry,
  diffContractList,
  splitTaggedSentence,
} from '../../../utils/DataContract/DataContractVersionUtils';
import { formatDateTime } from '../../../utils/date-time/DateTimeUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import Fqn from '../../../utils/Fqn';
import { Transi18next } from '../../../utils/i18next/LocalUtil';
import StatusBadgeV2 from '../../common/StatusBadge/StatusBadgeV2.component';
import { useGenericContext } from '../../Customization/GenericProvider/GenericContext';
import ContractDiffText from '../../data-contract/ContractDiffText/ContractDiffText';
import { DIFF_TEXT_CLASS } from '../../data-contract/ContractDiffText/ContractDiffText.constants';

const SLA_ICON_SIZE = 16;

/** The requirements contract validation checks, and where their outcome is. */
const SLA_CHECK_OUTCOME: Partial<
  Record<string, (validation: SlaValidation) => boolean | undefined>
> = {
  [DATA_CONTRACT_SLA.REFRESH_FREQUENCY]: (validation) =>
    validation.refreshFrequencyMet,
  [DATA_CONTRACT_SLA.TIME_AVAILABILITY]: (validation) =>
    validation.availabilityMet,
  [DATA_CONTRACT_SLA.MAX_LATENCY]: (validation) => validation.latencyMet,
};

const REFRESH_SOURCE_LABEL: Record<RefreshedAtSource, string> = {
  [RefreshedAtSource.SlaColumnProfile]: 'label.column-profile',
  [RefreshedAtSource.SystemProfile]: 'label.system-metric-plural',
  [RefreshedAtSource.LifeCycle]: 'label.life-cycle',
};

interface SlaEntry {
  key: string;
  i18nKey: string;
  values: { label: string; data: string };
}

const ContractSLA: React.FC<{
  contract: DataContract;
  latestContractResults?: DataContractResult;
  contractStatus?: string;
  /**
   * The SLA of the version this one is compared with (`{}` when it had none). Set only on the
   * version page; it marks what changed between the two.
   */
  previousSla?: DataContract['sla'];
}> = ({ contract, latestContractResults, contractStatus, previousSla }) => {
  const { t, i18n } = useTranslation();
  const { data: tableData } = useGenericContext();
  const slaValidation = latestContractResults?.slaValidation;

  const tableColumnNameMap = useMemo(() => {
    const columns = (tableData as Table | undefined)?.columns;
    if (!isEmpty(columns)) {
      const tableColumnNamesObject = new Map<string, string>();

      columns?.forEach((item) =>
        tableColumnNamesObject.set(
          item.fullyQualifiedName ?? '',
          getEntityName(item)
        )
      );

      return tableColumnNamesObject;
    }

    return null;
  }, [tableData]);

  const getSlaEntries = useCallback(
    (sla?: DataContract['sla']): SlaEntry[] => {
      const entries: SlaEntry[] = [];

      const frequency = sla?.refreshFrequency;
      if (frequency) {
        const { interval, unit } = frequency;
        const minuteLabel =
          interval === 1 ? 'label.minute-lowercase' : 'label.minute-plural';
        const description =
          unit === RefreshFrequencyUnit.Minute
            ? `${new Intl.NumberFormat(i18n.language).format(interval)} ${t(
                minuteLabel
              )}`
            : `${interval} ${lowerCase(unit)}`;
        entries.push({
          key: DATA_CONTRACT_SLA.REFRESH_FREQUENCY,
          i18nKey: 'message.freshness-sla-description',
          values: { label: t('label.freshness'), data: description },
        });
      }

      if (sla?.availabilityTime) {
        entries.push({
          key: DATA_CONTRACT_SLA.TIME_AVAILABILITY,
          i18nKey: 'message.completeness-sla-description',
          values: {
            label: t('label.completeness'),
            data: `${sla.availabilityTime}`,
          },
        });
      }

      if (sla?.maxLatency) {
        entries.push({
          key: DATA_CONTRACT_SLA.MAX_LATENCY,
          i18nKey: 'message.latency-sla-description',
          values: {
            label: t('label.latency'),
            data: `${sla.maxLatency.value} ${lowerCase(sla.maxLatency.unit)}`,
          },
        });
      }

      if (sla?.retention) {
        entries.push({
          key: DATA_CONTRACT_SLA.RETENTION,
          i18nKey: 'message.retention-sla-description',
          values: {
            label: t('label.retention'),
            data: `${sla.retention.period} ${lowerCase(sla.retention.unit)}`,
          },
        });
      }

      if (sla?.columnName) {
        // The version page has no table data to resolve the column's display name from.
        entries.push({
          key: DATA_CONTRACT_SLA.COLUMN_NAME,
          i18nKey: 'message.column-name-sla-description',
          values: {
            label: t('label.column'),
            data:
              tableColumnNameMap?.get(sla.columnName) ??
              Fqn.split(sla.columnName).at(-1) ??
              sla.columnName,
          },
        });
      }

      return entries;
    },
    [i18n.language, t, tableColumnNameMap]
  );

  const renderChangedSentence = useCallback(
    (item: SlaEntry, status: ContractDiffStatus, previous?: SlaEntry) => {
      const parts = splitTaggedSentence(t(item.i18nKey, item.values)).map(
        ({ text, bold, start }) => {
          const content =
            previous && text === item.values.data ? (
              <ContractDiffText
                previousValue={previous.values.data}
                value={text}
              />
            ) : (
              text
            );

          return bold ? (
            <Typography
              as="span"
              className={status === 'unchanged' ? 'tw:text-primary' : undefined}
              key={start}
              weight="bold">
              {content}
            </Typography>
          ) : (
            <Fragment key={start}>{content}</Fragment>
          );
        }
      );

      return status === 'unchanged' ? (
        parts
      ) : (
        <Typography
          as="span"
          className={DIFF_TEXT_CLASS[status]}
          data-testid={`diff-${status}`}>
          {parts}
        </Typography>
      );
    },
    [t]
  );

  const renderSLAData = useMemo(() => {
    const currentEntries = getSlaEntries(contract.sla);
    const entries: ContractListDiffEntry<SlaEntry>[] =
      previousSla === undefined
        ? currentEntries.map((item) => ({ item, status: 'unchanged' }))
        : diffContractList(
            getSlaEntries(previousSla),
            currentEntries,
            (entry) => entry.key
          );

    return entries.map(({ item, previous, status }) => {
      const isUnchanged =
        status === 'unchanged' &&
        (previous === undefined || previous.values.data === item.values.data);

      return {
        key: item.key,
        label: isUnchanged ? (
          <Transi18next
            i18nKey={item.i18nKey}
            renderElement={<strong className="tw:text-primary" />}
            values={item.values}
          />
        ) : (
          renderChangedSentence(item, status, previous)
        ),
      };
    });
  }, [contract.sla, previousSla, getSlaEntries, renderChangedSentence]);

  const renderOutcomeIcon = (key: string): ReactNode => {
    const outcomeOf = SLA_CHECK_OUTCOME[key];
    if (!slaValidation || !outcomeOf) {
      return (
        <TotalOccurrences
          className="sla-icon tw:text-fg-quaternary"
          size={SLA_ICON_SIZE}
        />
      );
    }
    const met = outcomeOf(slaValidation);
    if (met === true) {
      return (
        <SuccessfulTests
          aria-hidden={false}
          aria-label={t('label.passed')}
          className="sla-icon tw:text-fg-success-primary"
          data-testid={`sla-${key}-passed`}
          role="img"
          size={SLA_ICON_SIZE}
        />
      );
    }

    return met === false ? (
      <XCircle
        aria-hidden={false}
        aria-label={t('label.failed')}
        className="sla-icon tw:text-fg-error-primary"
        data-testid={`sla-${key}-failed`}
        role="img"
        size={SLA_ICON_SIZE}
      />
    ) : (
      <MinusCircle
        aria-hidden={false}
        aria-label={t('label.not-evaluated')}
        className="sla-icon tw:text-fg-quaternary"
        data-testid={`sla-${key}-not-evaluated`}
        role="img"
        size={SLA_ICON_SIZE}
      />
    );
  };

  if (isEmpty(renderSLAData)) {
    return null;
  }

  const inheritedIcon = contract.sla?.inherited ? (
    <Tooltip
      arrow
      excludeTriggerFromTabOrder
      title={t('label.inherited-entity', {
        entity: t('label.service-level-agreement'),
      })}
      triggerClassName="tw:inline-flex">
      <Inherit
        className="inherit-icon tw:cursor-pointer tw:text-utility-blue-700"
        size={14}
      />
    </Tooltip>
  ) : null;

  return (
    <Grid.Item
      className="layout-column contract-card-items tw:mb-8 tw:last:mb-0"
      data-testid="contract-sla-card"
      span={24}>
      <div className={CONTRACT_CARD_HEADER_CONTAINER_CLASS}>
        <div className="d-flex items-center gap-1">
          <Typography
            className="contract-card-header tw:min-w-fit tw:whitespace-nowrap"
            size="text-sm"
            weight="semibold">
            {t('label.service-level-agreement')}
          </Typography>
          {inheritedIcon}
        </div>
        <Divider dashed className="contract-dash-separator" />
      </div>

      <div className="sla-item-container">
        {renderSLAData.map((item) => (
          <div
            className="sla-item tw:mb-3 tw:flex tw:items-center tw:gap-2"
            key={item.key}>
            {renderOutcomeIcon(item.key)}
            <span className="sla-description tw:text-sm tw:text-tertiary">
              {item.label}
            </span>
          </div>
        ))}
      </div>

      {slaValidation && (
        <Box
          className="tw:mt-3"
          data-testid="sla-validation-result"
          direction="col"
          gap={1}>
          {contractStatus && (
            <Box align="center" gap={2}>
              <Typography size="text-sm">
                {`${t('label.entity-status', {
                  entity: t('label.service-level-agreement'),
                })} :`}
              </Typography>
              <StatusBadgeV2
                dataTestId="contract-status-card-item-sla-status"
                label={contractStatus}
                status={getContractStatusType(contractStatus)}
              />
            </Box>
          )}
          {slaValidation.lastRefreshedAt && slaValidation.refreshedAtSource && (
            <Typography
              color="secondary"
              data-testid="sla-last-refreshed"
              size="text-sm">
              {t('message.sla-last-refreshed', {
                time: formatDateTime(slaValidation.lastRefreshedAt),
                source: t(
                  REFRESH_SOURCE_LABEL[slaValidation.refreshedAtSource]
                ),
              })}
            </Typography>
          )}
          {slaValidation.message && (
            <Typography
              color="secondary"
              data-testid="sla-validation-message"
              size="text-sm">
              {slaValidation.message}
            </Typography>
          )}
        </Box>
      )}
    </Grid.Item>
  );
};

export default ContractSLA;
