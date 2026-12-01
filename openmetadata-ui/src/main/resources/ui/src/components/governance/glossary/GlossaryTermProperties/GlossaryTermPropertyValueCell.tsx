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
import { BadgeWithIcon, Typography } from '@openmetadata/ui-core-components';
import { AlertCircle } from '@openmetadata/ui-core-components/icons';
import { lazy } from 'react';
import { useTranslation } from 'react-i18next';
import { EffectiveGlossaryTermProperty } from '../../../../generated/entity/data/glossaryTerm';
import { GlossaryTermPropertyDatatype } from '../../../../generated/type/glossaryTermProperty';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import {
  formatPropertyValue,
  isHttpUrl,
  isMissingRequiredValue,
} from '../../../../utils/governance/glossary/GlossaryTermProperties.utils';
import withSuspenseFallback from '../../../AppRouter/withSuspenseFallback';

const RichTextEditorPreviewerV1 = withSuspenseFallback(
  lazy(() => import('../../../common/RichTextEditor/RichTextEditorPreviewerV1'))
);

interface GlossaryTermPropertyValueCellProps {
  entry: Pick<
    EffectiveGlossaryTermProperty,
    'property' | 'values' | 'references'
  >;
}

const GlossaryTermPropertyValueCell = ({
  entry,
}: GlossaryTermPropertyValueCellProps) => {
  const { t } = useTranslation();
  const { property, values, references } = entry;
  const testId = `glossary-term-property-value-${property.name}`;

  if (isMissingRequiredValue(entry)) {
    return (
      <span data-testid={`glossary-term-property-missing-${property.name}`}>
        <BadgeWithIcon
          color="error"
          iconLeading={AlertCircle}
          size="sm"
          type="color">
          {t('label.missing-required')}
        </BadgeWithIcon>
      </span>
    );
  }
  if (values.length === 0) {
    return (
      <Typography color="secondary" data-testid={testId} size="text-sm">
        {t('label.no-value')}
      </Typography>
    );
  }
  if (property.datatype === GlossaryTermPropertyDatatype.Markdown) {
    return (
      <div data-testid={testId}>
        <RichTextEditorPreviewerV1
          markdown={values.join('\n\n')}
          maxLength={160}
        />
      </div>
    );
  }
  if (property.datatype === GlossaryTermPropertyDatatype.EntityReference) {
    const names = (references ?? []).map((reference) =>
      reference.deleted
        ? t('label.deleted-entity', { entity: getEntityName(reference) })
        : getEntityName(reference)
    );

    return (
      <Typography
        color={names.length ? undefined : 'secondary'}
        data-testid={testId}
        size="text-sm">
        {names.length ? names.join(', ') : t('label.no-value')}
      </Typography>
    );
  }
  if (property.datatype === GlossaryTermPropertyDatatype.URL) {
    return (
      <Typography as="span" data-testid={testId} size="text-sm">
        {values.map((value, index) => (
          <span key={value}>
            {index > 0 && ', '}
            {isHttpUrl(value) ? (
              <a
                className="tw:text-brand-secondary tw:hover:underline"
                href={value}
                rel="noopener noreferrer"
                target="_blank">
                {value}
              </a>
            ) : (
              value
            )}
          </span>
        ))}
      </Typography>
    );
  }

  return (
    <Typography data-testid={testId} size="text-sm">
      {formatPropertyValue(property, values, t)}
    </Typography>
  );
};

export default GlossaryTermPropertyValueCell;
