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
  Button,
  Input,
  NativeSelect,
  TextArea,
  Typography,
} from '@openmetadata/ui-core-components';
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  BusinessProcess,
  ProcessCategory,
} from '../../../../generated/entity/data/businessProcess';
import { EntityReference } from '../../../../generated/entity/type';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { DerivedPermissionFlags } from '../../../../utils/PermissionDerivation';
import DomainSelectableList from '../../../common/DomainSelectableList/DomainSelectableList.component';
import { UserTeamSelectableList } from '../../../common/UserTeamSelectableList/UserTeamSelectableList.component';
import { isXmlName } from '../ProcessCanvas/bpmnProperties.utils';
import { MetaUpdate, ProcessCounts } from './ProcessPropertiesPanel.types';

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

const names = (references: EntityReference[] = []) =>
  references.map(getEntityName).join(', ');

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

  useEffect(
    () => setDraft({ displayName, name, description }),
    [displayName, name, description]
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

  return (
    <Box data-testid="process-meta-form" direction="col" gap={3}>
      <Input
        inputDataTestId="process-display-name"
        isReadOnly={!flags.canEditAll}
        label={t('label.display-name')}
        value={draft.displayName}
        onBlur={() => commit('displayName')}
        onChange={edit('displayName')}
      />
      <Input
        hint={isIdValid ? undefined : t('message.bpmn-process-id-invalid')}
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
        rows={4}
        value={draft.description}
        onBlur={() => commit('description')}
        onChange={edit('description')}
      />
      <Box direction="col" gap={1}>
        <Typography size="text-sm" weight="medium">
          {t('label.domain')}
        </Typography>
        <Box align="center" gap={2} justify="between">
          <Typography
            color="secondary"
            data-testid="process-domain"
            size="text-sm">
            {names(businessProcess.domains) || t('label.none')}
          </Typography>
          {flags.canEditDomains && (
            <DomainSelectableList
              hasPermission
              selectedDomain={businessProcess.domains?.[0]}
              onUpdate={(domain) =>
                onUpdate({ domains: domain ? [domain as EntityReference] : [] })
              }>
              <Button color="link-color" size="sm">
                {t('label.edit')}
              </Button>
            </DomainSelectableList>
          )}
        </Box>
      </Box>
      <NativeSelect
        data-testid="process-category"
        disabled={!flags.canEditAll}
        label={t('label.process-type')}
        options={[
          { label: t('label.none'), value: '' },
          ...CATEGORIES.map((category) => ({
            label: t(CATEGORY_LABELS[category]),
            value: category,
          })),
        ]}
        value={businessProcess.processCategory ?? ''}
        onChange={(event) =>
          onUpdate({
            processCategory: (event.target.value || undefined) as
              | ProcessCategory
              | undefined,
          })
        }
      />
      <Box direction="col" gap={1}>
        <Typography size="text-sm" weight="medium">
          {t('label.process-owner')}
        </Typography>
        <Box align="center" gap={2} justify="between">
          <Typography
            color="secondary"
            data-testid="process-owners"
            size="text-sm">
            {names(businessProcess.owners) || t('label.none')}
          </Typography>
          {flags.canEditOwners && (
            <UserTeamSelectableList
              hasPermission
              multiple={{ user: true, team: false }}
              owner={businessProcess.owners}
              onUpdate={(owners) => onUpdate({ owners: owners ?? [] })}>
              <Button color="link-color" size="sm">
                {t('label.edit')}
              </Button>
            </UserTeamSelectableList>
          )}
        </Box>
      </Box>
      <Box data-testid="process-counts" gap={4}>
        <Typography color="secondary" size="text-xs">
          {t('label.step-plural')}: {counts.steps}
        </Typography>
        <Typography color="secondary" size="text-xs">
          {t('label.lane-plural')}: {counts.lanes}
        </Typography>
        <Typography color="secondary" size="text-xs">
          {t('label.data-asset-plural')}: {counts.dataAssets}
        </Typography>
      </Box>
    </Box>
  );
};

export default ProcessMetaForm;
