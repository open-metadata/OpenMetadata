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
  Input,
  Select,
  SelectItemType,
  TextArea,
  Typography,
} from '@openmetadata/ui-core-components';
import { useQuery } from '@tanstack/react-query';
import { useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityType } from '../../../../enums/entity.enum';
import {
  BusinessProcess,
  ProcessCategory,
} from '../../../../generated/entity/data/businessProcess';
import { EntityReference } from '../../../../generated/entity/type';
import { getDomainList } from '../../../../rest/domainAPI';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { getEntityReferenceFromEntity } from '../../../../utils/EntityReferenceUtils';
import { DerivedPermissionFlags } from '../../../../utils/PermissionDerivation';
import { isXmlName } from '../ProcessCanvas/bpmnProperties.utils';
import { MetaUpdate, ProcessCounts } from './ProcessPropertiesPanel.types';
import { useProcessOwnerOptions } from './useProcessOwnerOptions';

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
const DOMAIN_OPTION_LIMIT = 1000;
const NO_VALUE = '';

const itemOf = (reference: EntityReference): SelectItemType => ({
  id: reference.id,
  label: getEntityName(reference),
});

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
  const [owner] = businessProcess.owners ?? [];
  const ownerName = owner ? getEntityName(owner) : '';
  const [ownerInput, setOwnerInput] = useState(ownerName);

  useEffect(
    () => setDraft({ displayName, name, description }),
    [displayName, name, description]
  );
  useEffect(() => setOwnerInput(ownerName), [ownerName]);

  const { data: domains } = useQuery({
    queryKey: ['business-process-domain-options'],
    queryFn: () => getDomainList({ limit: DOMAIN_OPTION_LIMIT }),
    enabled: flags.canEditDomains,
    select: ({ data }) =>
      data.map((entry) =>
        getEntityReferenceFromEntity(entry, EntityType.DOMAIN)
      ),
  });
  const ownerOptions = useProcessOwnerOptions(
    ownerInput === ownerName ? '' : ownerInput,
    flags.canEditOwners
  );

  const domainReferences = useMemo(
    () => [...(domain ? [domain] : []), ...(domains ?? [])],
    [domain, domains]
  );
  const domainItems = useMemo(
    () => [
      { id: NO_VALUE, label: t('label.no-domain') },
      ...domainReferences
        .filter(
          ({ id }, index, all) => all.findIndex((r) => r.id === id) === index
        )
        .map(itemOf),
    ],
    [domainReferences, t]
  );
  const ownerReferences = useMemo(
    () => [...(owner ? [owner] : []), ...ownerOptions],
    [owner, ownerOptions]
  );
  const ownerItems = useMemo(
    () =>
      ownerReferences
        .filter(
          ({ id }, index, all) => all.findIndex((r) => r.id === id) === index
        )
        .map(itemOf),
    [ownerReferences]
  );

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
    <Box data-testid="process-meta-form" direction="col" gap={4}>
      <Box className="tw:gap-0.5" direction="col">
        <Typography size="text-md" weight="semibold">
          {t('label.business-process')}
        </Typography>
        <Typography color="secondary" size="text-sm">
          {t('message.bpmn-nothing-selected')}
        </Typography>
      </Box>
      <Input
        inputDataTestId="process-display-name"
        isReadOnly={!flags.canEditAll}
        label={t('label.bpmn-display-name')}
        value={draft.displayName}
        onBlur={() => commit('displayName')}
        onChange={edit('displayName')}
      />
      <Input
        hint={isIdValid ? undefined : t('message.bpmn-process-id-invalid')}
        inputClassName="tw:font-mono"
        inputDataTestId="process-name"
        isInvalid={!isIdValid}
        isReadOnly={!flags.canEditAll}
        label={t('label.process-id')}
        value={draft.name}
        onBlur={() => commit('name')}
        onChange={edit('name')}
      />
      <TextArea
        data-testid="process-description"
        isReadOnly={!flags.canEditAll}
        label={t('label.description')}
        rows={3}
        value={draft.description}
        onBlur={() => commit('description')}
        onChange={edit('description')}
      />
      <Divider />
      <div className="tw:grid tw:grid-cols-2 tw:gap-3">
        <Select
          data-testid="process-domain"
          isDisabled={!flags.canEditDomains}
          items={domainItems}
          label={t('label.domain')}
          selectedKey={domain?.id ?? NO_VALUE}
          onSelectionChange={(key) => {
            const next = domainReferences.find(({ id }) => id === key);
            void onUpdate({ domains: next ? [next] : [] });
          }}>
          {(item) => (
            <Select.Item id={item.id} key={item.id}>
              {item.label}
            </Select.Item>
          )}
        </Select>
        <Select
          data-testid="process-category"
          isDisabled={!flags.canEditAll}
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
        </Select>
      </div>
      <Select.ComboBox
        allowsEmptyCollection
        data-testid="process-owners"
        defaultFilter={() => true}
        inputValue={ownerInput}
        isDisabled={!flags.canEditOwners}
        items={ownerItems}
        label={t('label.process-owner')}
        placeholder={t('label.unassigned')}
        selectedKey={owner?.id ?? null}
        shortcut={false}
        onInputChange={setOwnerInput}
        onSelectionChange={(key) => {
          const next = ownerReferences.find(({ id }) => id === key);
          if (next) {
            void onUpdate({ owners: [next] });
          } else if (!key && owner) {
            void onUpdate({ owners: [] });
          }
        }}>
        {(item) => (
          <Select.Item id={item.id} key={item.id}>
            {item.label}
          </Select.Item>
        )}
      </Select.ComboBox>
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
              className="tw:tabular-nums"
              size="text-lg"
              weight="semibold">
              {value}
            </Typography>
            <Typography color="secondary" size="text-xs">
              {label}
            </Typography>
          </div>
        ))}
      </div>
    </Box>
  );
};

export default ProcessMetaForm;
