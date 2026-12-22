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
  Badge,
  Card,
  Divider,
  Grid,
  Typography,
} from '@openmetadata/ui-core-components';
import { getLayoutGutter } from '../../../utils/common/layout.utils';

import classNames from 'classnames';
import { isEmpty } from 'lodash';
import { useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { NO_DATA_PLACEHOLDER } from '../../../constants/constants';
import {
  ContractSecurity,
  Policy,
  RowFilter,
} from '../../../generated/entity/data/dataContract';
import { Table } from '../../../generated/entity/data/table';
import {
  diffContractList,
  diffNestedContractList,
  keyContractItems,
  splitContractClassification,
} from '../../../utils/DataContract/DataContractVersionUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { toUniqueKeys } from '../../../utils/StringUtils';
import { useGenericContext } from '../../Customization/GenericProvider/GenericContext';
import ContractDiffText from '../../data-contract/ContractDiffText/ContractDiffText';

const getPolicyName = (policy: Policy) => policy.accessPolicy;

const getRowFilterName = (filter: RowFilter) => filter.columnName;

const renderRowFilterValues = (filter: RowFilter) => {
  const values = filter.values ?? [];
  const keys = toUniqueKeys(values);

  return values.map((item, index) => (
    <span
      className="row-filter-value tw:mr-1.5 tw:font-semibold"
      key={keys[index]}>{`${item}${
      values.length === index + 1 ? '' : ','
    }`}</span>
  ));
};

const ContractSecurityCard: React.FC<{
  security?: ContractSecurity;
  /**
   * The security of the version this one is compared with (`{}` when it had none). Set only on
   * the version page; it marks what changed between the two.
   */
  previousSecurity?: ContractSecurity;
}> = ({ security, previousSecurity }) => {
  const { t } = useTranslation();
  const { data: tableData } = useGenericContext();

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

  const isDiffView = previousSecurity !== undefined;

  const classificationEntries = useMemo(
    () =>
      diffContractList(
        splitContractClassification(
          isDiffView
            ? previousSecurity?.dataClassification
            : security?.dataClassification
        ),
        splitContractClassification(security?.dataClassification),
        (item) => item
      ),
    [isDiffView, previousSecurity, security?.dataClassification]
  );

  const policyEntries = useMemo(
    () =>
      diffContractList(
        keyContractItems(
          isDiffView ? previousSecurity?.policies : security?.policies,
          getPolicyName
        ),
        keyContractItems(security?.policies, getPolicyName),
        (entry) => entry.key
      ),
    [isDiffView, previousSecurity, security?.policies]
  );

  // Each policy carries its identity and row-filter diffs, so its card renders from one entry.
  const policyCards = useMemo(
    () =>
      policyEntries.map(
        ({ item: { key, value: policy }, previous, status }) => {
          // A matched previous policy is compared even when it stored no list, so values added to
          // it, or every value removed from it, are still marked.
          const previousPolicy = previous?.value;

          return {
            key,
            policy,
            status,
            identityEntries: diffNestedContractList(
              policy.identities,
              previousPolicy && (previousPolicy.identities ?? []),
              status,
              (identity) => identity
            ),
            rowFilterEntries: diffNestedContractList(
              keyContractItems(policy.rowFilters, getRowFilterName),
              previousPolicy &&
                keyContractItems(
                  previousPolicy.rowFilters ?? [],
                  getRowFilterName
                ),
              status,
              (entry) => entry.key
            ),
          };
        }
      ),
    [policyEntries]
  );

  const renderSecurityPolicies = useMemo(() => {
    return policyCards.map((card, index) => (
      <Card
        className="contract-security-policy-card tw:mb-5 tw:overflow-visible tw:text-sm tw:leading-[1.5715] tw:text-primary tw:tabular-nums"
        key={card.key}>
        <div
          className={classNames(
            'tw:-mb-px tw:flex tw:min-h-12 tw:items-center tw:border-b',
            'tw:border-black/6 tw:px-3.5 tw:py-3 tw:text-base tw:leading-[1.5715]',
            'tw:font-medium tw:text-black/85 tw:dark:border-secondary',
            'tw:dark:text-primary'
          )}>
          <div className="tw:inline-block tw:flex-1 tw:overflow-hidden tw:text-ellipsis tw:whitespace-nowrap">
            <Typography
              className="access-policy-label tw:text-secondary"
              size="text-sm"
              weight="medium">{`${t('label.access-policy')}: `}</Typography>
            <Typography
              className="access-policy-value"
              data-testid={`contract-security-access-policy-${index}`}
              size="text-sm"
              weight="medium">
              <ContractDiffText
                status={card.status}
                value={card.policy.accessPolicy || NO_DATA_PLACEHOLDER}
              />
            </Typography>
          </div>
        </div>
        <div className="tw:rounded-xl tw:border-t tw:border-utility-gray-200 tw:py-3 tw:pl-3">
          <div className="contract-security-policy-card-identity-container">
            <Typography
              className="contract-security-policy-subtitle-label tw:mb-1.25 tw:block tw:text-secondary"
              size="text-sm"
              weight="medium">
              {t('label.identities')}
            </Typography>

            {isEmpty(card.identityEntries)
              ? NO_DATA_PLACEHOLDER
              : card.identityEntries.map(
                  ({ item: identity, status: identityStatus }) => (
                    <Badge
                      bordered={false}
                      className="tw:mr-2.5 tw:mb-2.5 tw:inline-flex tw:max-w-full tw:whitespace-normal tw:font-medium"
                      color="gray"
                      data-testid={`contract-security-identities-${index}-${identity}`}
                      key={identity}
                      size="sm"
                      type="color">
                      <ContractDiffText
                        status={identityStatus}
                        value={identity}
                      />
                    </Badge>
                  )
                )}
          </div>

          {!isEmpty(card.rowFilterEntries) && (
            <>
              <Divider dashed className="contract-dash-separator tw:my-3" />

              <div className="contract-security-policy-card-row-filter-container">
                <Typography
                  className="contract-security-policy-subtitle-label tw:mb-1.25 tw:block tw:text-secondary"
                  size="text-sm"
                  weight="medium">
                  {t('label.row-filter-plural')}
                </Typography>

                {card.rowFilterEntries.map(
                  (
                    {
                      item: { key: filterKey, value: filter },
                      previous: previousEntry,
                      status: filterStatus,
                    },
                    filterIndex
                  ) => {
                    const previousFilter = previousEntry?.value;
                    const columnLabel = `${
                      tableColumnNameMap?.get(filter.columnName ?? '') ??
                      filter.columnName ??
                      NO_DATA_PLACEHOLDER
                    } = `;

                    return (
                      <Badge
                        bordered={false}
                        className="tw:mr-2.5 tw:mb-2.5 tw:inline-flex tw:max-w-full tw:whitespace-normal tw:font-medium"
                        color="gray"
                        data-testid={`contract-security-rowFilter-${index}-${filterIndex}`}
                        key={filterKey}
                        size="sm"
                        type="color">
                        {isDiffView ? (
                          <ContractDiffText
                            previousValue={
                              previousFilter &&
                              `${columnLabel}${previousFilter.values?.join(
                                ', '
                              )}`
                            }
                            status={filterStatus}
                            value={`${columnLabel}${filter.values?.join(', ')}`}
                          />
                        ) : (
                          <>
                            {columnLabel}
                            {renderRowFilterValues(filter)}
                          </>
                        )}
                      </Badge>
                    );
                  }
                )}
              </div>
            </>
          )}
        </div>
      </Card>
    ));
  }, [policyCards, isDiffView, tableColumnNameMap, t]);

  return (
    <Grid
      className="layout-row layout-grid contract-security-component-container tw:w-4/5"
      style={{ ...getLayoutGutter(0, 26) }}>
      <Grid.Item className="layout-column" span={24}>
        <Card
          className="contract-security-classification-container tw:overflow-visible tw:px-5 tw:py-4 tw:text-sm tw:leading-[1.5715] tw:text-primary tw:tabular-nums"
          data-testid="contract-security-classification">
          <Typography
            className="contract-security-classification-label tw:mb-2 tw:block tw:text-secondary"
            size="text-sm"
            weight="semibold">
            {t('label.classification')}
          </Typography>

          {isEmpty(classificationEntries)
            ? NO_DATA_PLACEHOLDER
            : classificationEntries.map(({ item, status }) => (
                <Badge
                  bordered={false}
                  className="tw:mr-2 tw:inline-flex tw:max-w-full tw:whitespace-normal tw:font-medium"
                  color="pink"
                  data-testid="contract-security-classification-tag"
                  key={item}
                  size="sm"
                  type="color">
                  <ContractDiffText status={status} value={item} />
                </Badge>
              ))}
        </Card>
      </Grid.Item>

      {!isEmpty(policyEntries) && (
        <Grid.Item
          className="layout-column"
          data-testid="contract-security-policy-container"
          span={24}>
          <Typography
            className="contract-security-policy-label tw:mb-2 tw:block tw:text-secondary"
            size="text-sm"
            weight="semibold">
            {t('label.policy-plural')}
          </Typography>

          {renderSecurityPolicies}
        </Grid.Item>
      )}
    </Grid>
  );
};

export default ContractSecurityCard;
