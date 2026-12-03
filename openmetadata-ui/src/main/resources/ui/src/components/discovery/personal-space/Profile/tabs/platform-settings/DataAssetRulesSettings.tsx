/*
 *  Copyright 2023 Collate.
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
  Table,
  TableCard,
  Toggle,
  Typography,
} from '@openmetadata/ui-core-components';
import { useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { SemanticsRule } from '../../../../../../generated/settings/settings';
import RichTextEditorPreviewerNew from '../../../../../common/RichTextEditor/RichTextEditorPreviewNew';
import {
  DataAssetRuleRow,
  getDataAssetRuleRows,
  useSemanticsRulesState,
} from '../../../../../DataAssetRules/DataAssetRules.component';
import DataProductMembershipApprovalSetting from '../../../../../DataAssetRules/DataProductMembershipApprovalSetting';
import { SettingsSkeleton } from './SettingsFormLayout';

/** Rules are toggled on and off in place; adding rules is not supported yet. */
const DataAssetRulesSettings = () => {
  const { t } = useTranslation();
  const {
    semanticsRules,
    isLoading,
    isSaveLoading,
    toggleRuleEnabled,
    membershipApproval,
    toggleMembershipApproval,
  } = useSemanticsRulesState();
  const rows = getDataAssetRuleRows(semanticsRules, {
    name: t('label.require-data-product-membership-approval'),
    description: t('message.require-data-product-membership-approval'),
    enabled: membershipApproval,
  });

  const columns = useMemo(
    () => [
      { id: 'name', label: t('label.name'), className: 'tw:w-60' },
      { id: 'description', label: t('label.description') },
      { id: 'enabled', label: t('label.enabled'), className: 'tw:w-28' },
    ],
    [t]
  );

  const toggleRule = (rule: SemanticsRule) =>
    toggleRuleEnabled(rule.name, !rule.enabled).catch(() => undefined);

  const renderCell = (rule: DataAssetRuleRow, columnId: string) => {
    if (columnId === 'name') {
      return (
        <Typography size="text-sm" weight="medium">
          {rule.name}
        </Typography>
      );
    }

    if (columnId === 'description') {
      return <RichTextEditorPreviewerNew markdown={rule.description ?? ''} />;
    }

    return rule.kind === 'membership-approval' ? (
      <DataProductMembershipApprovalSetting
        enabled={rule.enabled}
        isSaving={isSaveLoading}
        onChange={toggleMembershipApproval}
      />
    ) : (
      <Toggle
        aria-label={t('label.enabled')}
        data-testid={`toggle-${rule.name}`}
        isDisabled={isSaveLoading}
        isSelected={Boolean(rule.enabled)}
        size="sm"
        onChange={() => toggleRule(rule)}
      />
    );
  };

  if (isLoading) {
    return <SettingsSkeleton rows={5} />;
  }

  return (
    <Box data-testid="data-asset-rules-settings" direction="col">
      <TableCard.Root size="compact" variant="muted">
        <Table
          aria-label={t('label.data-asset-rules')}
          data-testid="data-asset-rules-table"
          size="compact">
          <Table.Header columns={columns}>
            {(column) => (
              <Table.Head
                className={column.className}
                id={column.id}
                isRowHeader={column.id === 'name'}
                key={column.id}
                label={column.label}
              />
            )}
          </Table.Header>
          <Table.Body items={rows}>
            {(rule) => (
              <Table.Row
                columns={columns}
                data-testid={`data-asset-rule-${rule.name}`}
                id={rule.id}
                key={rule.id}>
                {(column) => (
                  <Table.Cell className={column.className} key={column.id}>
                    {renderCell(rule, column.id)}
                  </Table.Cell>
                )}
              </Table.Row>
            )}
          </Table.Body>
        </Table>
      </TableCard.Root>
    </Box>
  );
};

export default DataAssetRulesSettings;
