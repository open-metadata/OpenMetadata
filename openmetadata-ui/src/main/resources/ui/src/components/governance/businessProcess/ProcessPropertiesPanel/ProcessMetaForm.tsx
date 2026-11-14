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
  Box,
  Divider,
  Select,
  SelectItemType,
  Typography,
} from '@openmetadata/ui-core-components';
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  BusinessProcess,
  ProcessCategory,
} from '../../../../generated/entity/data/businessProcess';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { DerivedPermissionFlags } from '../../../../utils/PermissionDerivation';
import {
  useDomainOptions,
  useUserTeamOptions,
} from '../../../Glossary/hooks/useEntityReferenceOptions';
import { isXmlName } from '../ProcessCanvas/bpmnProperties.utils';
import { MetaUpdate, ProcessCounts } from './ProcessPropertiesPanel.types';
import { InputField, SelectField, TextAreaField } from './PanelFields';
import ReferenceComboBox from './ReferenceComboBox';

interface ProcessMetaFormProps {
  businessProcess: BusinessProcess;
  counts: ProcessCounts;
  flags: Pick<
    DerivedPermissionFlags,
    'canEditAll' | 'canEditDomains' | 'canEditOwners'
  >;
  onUpdate: (update: MetaUpdate) => Promise<void>;
}

const CATEGORY_LABELS: Record<ProcessCategory, string> = {
  [ProcessCategory.Core]: 'label.process-category-core',
  [ProcessCategory.Management]: 'label.process-category-management',
  [ProcessCategory.Supporting]: 'label.process-category-supporting',
};
const CATEGORIES = Object.values(ProcessCategory);
const NO_VALUE = '';

const ProcessMetaForm = ({
  businessProcess,
  counts,
  flags,
  onUpdate,
}: ProcessMetaFormProps) => {
  const { t } = useTranslation();
  const { displayName = '', name, description = '' } = businessProcess;
  const [draft, setDraft] = useState({ displayName, name, description });
  const isIdValid = isXmlName(draft.name);
  const [domain] = businessProcess.domains ?? [];
  const [owner, ...otherOwners] = businessProcess.owners ?? [];

  useEffect(
    () => setDraft({ displayName, name, description }),
    [displayName, name, description]
  );

  const domainPicker = useDomainOptions();
  const ownerPicker = useUserTeamOptions();

  const commit = (field: 'displayName' | 'name' | 'description') => {
    const value = draft[field];
    const isUnchanged =
      value === businessProcess[field] || (!value && !businessProcess[field]);
    if (!isUnchanged && (field !== 'name' || isIdValid)) {
      void onUpdate({ [field]: value });
    }
  };
  const edit = (field: keyof typeof draft) => (value: string) =>
    setDraft((current) => ({
      ...current,
      [field]: field === 'name' ? value.replaceAll(/\s/g, '') : value,
    }));

  const categoryItems: SelectItemType[] = [
    { id: NO_VALUE, label: t('label.none') },
    ...CATEGORIES.map((category) => ({
      id: category,
      label: t(CATEGORY_LABELS[category]),
    })),
  ];
  const stats = [
    { label: t('label.step-plural'), value: counts.steps, testId: 'steps' },
    { label: t('label.lane-plural'), value: counts.lanes, testId: 'lanes' },
    {
      label: t('label.bpmn-data-assets'),
      value: counts.dataAssets,
      testId: 'data-assets',
    },
  ];

  return (
    <Box
      className="tw:**:data-label:leading-[normal]"
      data-testid="process-meta-form"
      direction="col"
      gap={4}>
      <Box className="tw:gap-0.5" direction="col">
        <Typography
          className="tw:leading-[normal]"
          size="text-md"
          weight="semibold">
          {t('label.business-process')}
        </Typography>
        <Typography
          className="tw:text-[13px] tw:leading-[normal]"
          color="secondary"
          size="text-sm">
          {t('message.bpmn-nothing-selected')}
        </Typography>
      </Box>
      <InputField
        canEdit={flags.canEditAll}
        inputDataTestId="process-display-name"
        label={t('label.bpmn-display-name')}
        value={draft.displayName}
        onBlur={() => commit('displayName')}
        onChange={edit('displayName')}
      />
      <InputField
        canEdit={flags.canEditAll}
        hint={isIdValid ? undefined : t('message.bpmn-process-id-invalid')}
        inputClassName="tw:font-mono"
        inputDataTestId="process-name"
        isInvalid={!isIdValid}
        label={t('label.process-id')}
        value={draft.name}
        onBlur={() => commit('name')}
        onChange={edit('name')}
      />
      <TextAreaField
        canEdit={flags.canEditAll}
        data-testid="process-description"
        label={t('label.description')}
        rows={3}
        size="sm"
        value={draft.description}
        onBlur={() => commit('description')}
        onChange={edit('description')}
      />
      <Divider />
      <div className="tw:grid tw:grid-cols-2 tw:gap-3">
        <ReferenceComboBox
          canEdit={flags.canEditDomains}
          label={t('label.domain')}
          noneLabel={t('label.no-domain')}
          picker={domainPicker}
          selected={domain}
          testId="process-domain"
          onChange={(next) => void onUpdate({ domains: next ? [next] : [] })}
        />
        <SelectField
          canEdit={flags.canEditAll}
          data-testid="process-category"
          items={categoryItems}
          label={t('label.process-type')}
          selectedKey={businessProcess.processCategory ?? NO_VALUE}
          onSelectionChange={(key) =>
            void onUpdate({
              processCategory: (key || undefined) as
                | ProcessCategory
                | undefined,
            })
          }>
          {(item) => (
            <Select.Item id={item.id} key={item.id}>
              {item.label}
            </Select.Item>
          )}
        </SelectField>
      </div>
      <ReferenceComboBox
        canEdit={flags.canEditOwners}
        hint={
          otherOwners.length > 0
            ? t('message.bpmn-other-owners', {
                owners: otherOwners.map(getEntityName).join(', '),
              })
            : undefined
        }
        label={t('label.process-owner')}
        noneLabel={t('label.unassigned')}
        picker={ownerPicker}
        selected={owner}
        testId="process-owners"
        onChange={(next) =>
          void onUpdate({
            owners: next
              ? [next, ...otherOwners.filter(({ id }) => id !== next.id)]
              : otherOwners,
          })
        }
      />
      <Divider />
      <div
        className="tw:grid tw:grid-cols-3 tw:gap-2"
        data-testid="process-counts">
        {stats.map(({ label, value, testId }) => (
          <div
            className="tw:flex tw:flex-col tw:gap-0.5 tw:rounded-lg tw:border tw:border-secondary tw:p-2.5"
            data-testid={`process-count-${testId}`}
            key={testId}>
            <Typography
              className="tw:leading-[normal] tw:tabular-nums"
              size="text-lg"
              weight="semibold">
              {value}
            </Typography>
            <Typography
              className="tw:leading-[normal]"
              color="secondary"
              size="text-xs">
              {label}
            </Typography>
          </div>
        ))}
      </div>
    </Box>
  );
};

export default ProcessMetaForm;
