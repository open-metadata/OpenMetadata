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
  Input,
  Toggle,
  Typography,
} from '@openmetadata/ui-core-components';
import { useId } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityReference } from '../../../../generated/entity/type';
import { GlossaryTermPropertyDatatype } from '../../../../generated/type/glossaryTermProperty';
import { MULTI_VALUED_DATATYPES } from '../../../../utils/governance/glossary/GlossaryTermProperties.constants';
import {
  GlossaryTermPropertyDraft,
  GlossaryTermPropertyDraftErrors,
  GlossaryTermPropertyMode,
  GlossaryTermPropertyValueInputProps,
} from '../../../../utils/governance/glossary/GlossaryTermProperties.types';
import GlossaryTermPropertyEntityTypesField from './GlossaryTermPropertyEntityTypesField';
import GlossaryTermPropertyEnumField from './GlossaryTermPropertyEnumField';
import GlossaryTermPropertyTypeField from './GlossaryTermPropertyTypeField';
import GlossaryTermPropertyValueInput from './GlossaryTermPropertyValueInput';

interface GlossaryTermPropertyFieldsProps {
  mode: GlossaryTermPropertyMode;
  draft: GlossaryTermPropertyDraft;
  errors: GlossaryTermPropertyDraftErrors;
  /** What the value input validates and renders against; the stored definition wins over the draft. */
  valueProperty: GlossaryTermPropertyValueInputProps['property'];
  valueLabel: string;
  /** False for a glossary, which stores no values, and for a caller who cannot edit them. */
  showValue: boolean;
  isValueRequired: boolean;
  /** A glossary definition always applies to every term, so it has no child-terms switch. */
  isGlossary: boolean;
  references?: EntityReference[];
  nameValue: string;
  /** Names the entity the modal edits; the subtitle changes with the mode. */
  subtitle: string;
  note?: string;
  onChange: (changes: Partial<GlossaryTermPropertyDraft>) => void;
}

interface GlossaryTermPropertyTypeOptionsProps {
  datatype: GlossaryTermPropertyDatatype;
  draft: GlossaryTermPropertyDraft;
  errors: GlossaryTermPropertyDraftErrors;
  onChange: (changes: Partial<GlossaryTermPropertyDraft>) => void;
}

const GlossaryTermPropertyTypeOptions = ({
  datatype,
  draft,
  errors,
  onChange,
}: GlossaryTermPropertyTypeOptionsProps) => (
  <>
    {datatype === GlossaryTermPropertyDatatype.Enum && (
      <GlossaryTermPropertyEnumField
        error={errors.enumValues}
        value={draft.enumValuesText}
        onChange={(enumValuesText) => onChange({ enumValuesText })}
      />
    )}
    {datatype === GlossaryTermPropertyDatatype.EntityReference && (
      <GlossaryTermPropertyEntityTypesField
        error={errors.entityTypes}
        value={draft.entityTypes}
        onChange={(entityTypes) => onChange({ entityTypes })}
      />
    )}
  </>
);

interface GlossaryTermPropertySwitchesProps {
  draft: GlossaryTermPropertyDraft;
  isGlossary: boolean;
  onChange: (changes: Partial<GlossaryTermPropertyDraft>) => void;
}

const GlossaryTermPropertySwitches = ({
  draft,
  isGlossary,
  onChange,
}: GlossaryTermPropertySwitchesProps) => {
  const { t } = useTranslation();

  return (
    <Box direction="col" gap={3}>
      <Toggle
        data-testid="property-required"
        hint={t('message.glossary-term-property-required-hint')}
        isSelected={draft.required}
        label={t('label.required')}
        onChange={(required) => onChange({ required })}
      />
      {!isGlossary && (
        <Toggle
          data-testid="property-inheritable"
          hint={t('message.glossary-term-property-inheritable-hint')}
          isSelected={draft.inheritable}
          label={t('label.apply-to-child-terms')}
          onChange={(inheritable) => onChange({ inheritable })}
        />
      )}
    </Box>
  );
};

const GlossaryTermPropertyFields = ({
  mode,
  draft,
  errors,
  valueProperty,
  valueLabel,
  showValue,
  isValueRequired,
  isGlossary,
  references,
  nameValue,
  subtitle,
  note,
  onChange,
}: GlossaryTermPropertyFieldsProps) => {
  const { t } = useTranslation();
  const descriptionLabelId = useId();
  const isNew = mode === 'new';
  const isValueMode = mode === 'value';
  const nameError = errors.displayName;
  const { datatype } = valueProperty;

  return (
    <Box direction="col" gap={4}>
      <Typography color="secondary" size="text-sm">
        {subtitle}
      </Typography>
      <Input
        hint={nameError ? t(nameError.key, nameError.values) : undefined}
        inputDataTestId="property-name-input"
        isDisabled={isValueMode}
        isInvalid={Boolean(nameError)}
        label={t('label.name')}
        placeholder={t('label.property-name-example')}
        value={nameValue}
        onChange={(displayName) => onChange({ displayName })}
      />

      <GlossaryTermPropertyTypeField
        datatype={datatype}
        isLocked={!isNew}
        onChange={(next) =>
          onChange({ datatype: next, value: '', multiValued: false })
        }
      />

      {note && (
        <Typography
          className="tw:-mt-2 tw:text-warning-primary"
          data-testid="property-type-note"
          size="text-xs">
          {note}
        </Typography>
      )}

      {!isValueMode && (
        <GlossaryTermPropertyTypeOptions
          datatype={datatype}
          draft={draft}
          errors={errors}
          onChange={onChange}
        />
      )}

      {isNew && MULTI_VALUED_DATATYPES.includes(datatype) && (
        <Toggle
          data-testid="property-multi-valued"
          hint={t('message.glossary-term-property-multi-valued-hint')}
          isSelected={draft.multiValued}
          label={t('label.allow-multiple-values')}
          onChange={(multiValued) => onChange({ multiValued, value: '' })}
        />
      )}

      {showValue && (
        <GlossaryTermPropertyValueInput
          error={errors.value}
          isRequired={isValueRequired}
          label={valueLabel}
          property={valueProperty}
          references={references}
          testId="property-value-input"
          value={draft.value}
          onChange={(value) => onChange({ value })}
        />
      )}

      {!isValueMode && (
        <div className="tw:flex tw:flex-col tw:gap-1.5">
          <div className="tw:flex tw:flex-col">
            <Typography
              as="span"
              id={descriptionLabelId}
              size="text-sm"
              weight="medium">
              {t('label.description')}
            </Typography>
            <Typography as="span" color="secondary" size="text-sm">
              {t('label.optional')}
            </Typography>
          </div>
          <Input
            aria-labelledby={descriptionLabelId}
            inputDataTestId="property-description-input"
            placeholder={t('label.what-this-property-captures')}
            value={draft.description}
            onChange={(description) => onChange({ description })}
          />
        </div>
      )}

      {!isValueMode && (
        <GlossaryTermPropertySwitches
          draft={draft}
          isGlossary={isGlossary}
          onChange={onChange}
        />
      )}
    </Box>
  );
};

export default GlossaryTermPropertyFields;
