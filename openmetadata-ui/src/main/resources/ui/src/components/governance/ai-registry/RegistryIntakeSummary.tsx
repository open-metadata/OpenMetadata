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
import { Box, Card, Typography } from '@openmetadata/ui-core-components';
import { Stars01 } from '@openmetadata/ui-core-components/icons';
import type { TFunction } from 'i18next';
import { useTranslation } from 'react-i18next';
import { ENTITY_ICON_MAPPER } from '../../../constants/Assets.constants';
import { REGISTRY_TYPE_LABELS } from './RegistryAssetForm.constants';
import { RegistryField, RegistryValues } from './RegistryAssetForm.types';
import {
  registryFieldName,
  registrySummaryValue,
} from './RegistryAssetForm.utils';

function skillSource(values: RegistryValues, t: TFunction) {
  if (values.uploadMode) {
    return [t('label.uploaded'), values.uploadedPackageName]
      .filter(Boolean)
      .join(' · ');
  }
  if (values.source_type?.id !== 'Git') {
    return t('label.ai-registry');
  }
  const repo = registrySummaryValue(values.source_repo).trim();
  const path = registrySummaryValue(values.source_path).trim();
  const ref = registrySummaryValue(values.source_ref).trim();
  const location =
    repo && path
      ? `${repo.replace(/\/+$/, '')}/${path.replace(/^\/+/, '')}`
      : repo || path;

  return [location || t('label.skill-source-git'), ref]
    .filter(Boolean)
    .join(' @ ');
}

function skillReviewItems(values: RegistryValues, t: TFunction) {
  const hasScript = values.files?.some(
    (file) =>
      file.kind?.trim().toLowerCase() === 'script' ||
      /^scripts?\//i.test(file.path)
  );
  let runsScripts = '';
  if (hasScript) {
    runsScripts = t('label.yes');
  } else if (values.uploadMode || values.source_type?.id !== 'Git') {
    runsScripts = t('label.no');
  }
  const tools = registrySummaryValue(values.allowedTools)
    .split('\n')
    .map((tool) => tool.trim())
    .filter(Boolean);

  return [
    ['owner-plural', registrySummaryValue(values.owners)],
    ['source', skillSource(values, t)],
    ['runs-scripts', runsScripts],
    ['allowed-tools', tools.join(', ')],
    ['data-referenced', registrySummaryValue(values.dataSources)],
    ['loaded-by', registrySummaryValue(values.usedByAgents)],
  ];
}

export default function RegistryIntakeSummary({
  fields,
  kind,
  skillRegistration,
  values,
}: {
  fields: RegistryField[];
  skillRegistration: boolean;
  kind: keyof typeof REGISTRY_TYPE_LABELS;
  values: RegistryValues;
}) {
  const { t } = useTranslation();

  const entityType = kind === 'agent' ? 'dynamicAgent' : kind;
  const Icon = skillRegistration
    ? Stars01
    : ENTITY_ICON_MAPPER[entityType].icon;
  const title =
    registrySummaryValue(values.displayName) ||
    registrySummaryValue(values.name);
  const subtitle = [
    t(`label.${REGISTRY_TYPE_LABELS[kind]}`),
    registrySummaryValue(values.domains),
    registrySummaryValue(values.dataProducts),
  ]
    .filter(Boolean)
    .join(' · ');

  const renderItem = (label: string, value: string, key = label) => (
    <div key={key}>
      <dt>{t(`label.${label}`)}</dt>
      <dd>{value || '—'}</dd>
    </div>
  );

  const renderField = (field: RegistryField) => {
    const raw = values[registryFieldName(field)];
    let value = registrySummaryValue(raw);
    if (typeof raw === 'boolean') {
      value = t(raw ? 'label.yes' : 'label.no');
    }
    if (field.path === 'source.type' && value === 'Managed') {
      value = t('label.ai-registry');
    }
    const inHeader =
      ['displayName', 'domains', 'dataProducts'].includes(field.path) ||
      (field.path === 'name' && title === value);
    const label = field.path === 'allowedTools' ? 'allowed-tools' : field.label;

    return value && !inHeader ? renderItem(label, value, field.path) : null;
  };

  return (
    <Card
      className={
        skillRegistration
          ? 'registry-skill-review-card tw:shadow-sm'
          : undefined
      }
      variant={skillRegistration ? 'default' : 'outlined'}>
      <Card.Content
        className={skillRegistration ? 'tw:px-4.5 tw:py-4' : undefined}>
        <Box direction="col" gap={4}>
          <Box
            align={skillRegistration ? 'start' : 'center'}
            className={skillRegistration ? 'tw:gap-3.5' : undefined}
            gap={3}>
            <span className="tw:grid tw:size-11 tw:shrink-0 tw:place-items-center tw:rounded-lg tw:bg-utility-blue-50 tw:text-utility-blue-700">
              <Icon aria-hidden="true" className="tw:size-5" />
            </span>
            <Box className="tw:min-w-0 tw:break-words" direction="col">
              <Typography as="h4" size="text-md" weight="bold">
                {title}
              </Typography>
              <Typography color="secondary" size="text-xs">
                {subtitle}
              </Typography>
            </Box>
          </Box>
          <dl className="registry-intake-summary">
            {skillRegistration
              ? skillReviewItems(values, t).map(([label, value]) =>
                  renderItem(label, value)
                )
              : fields.map(renderField)}
          </dl>
        </Box>
      </Card.Content>
    </Card>
  );
}
