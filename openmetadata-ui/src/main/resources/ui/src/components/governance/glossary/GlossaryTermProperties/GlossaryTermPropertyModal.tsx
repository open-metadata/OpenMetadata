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
  Button,
  Dialog,
  Modal,
  ModalOverlay,
} from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { isEmpty } from 'lodash';
import { useMemo, useState } from 'react';
import { useGlossaryStore } from '../../../Glossary/useGlossary.store';
import { TFunction } from 'i18next';
import { useTranslation } from 'react-i18next';
import { useGlossaryTermPropertyPatch } from '../../../../hooks/governance/glossary/useGlossaryTermPropertyPatch';
import { getGlossaryPropertyImpact } from '../../../../rest/glossaryAPI';
import { GlossaryTermProperty } from '../../../../generated/type/glossaryTermProperty';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import {
  GlossaryPropertyOwnerType,
  GlossaryTermPropertyDraft,
  GlossaryTermPropertyDraftErrors,
  GlossaryTermPropertyImpactItem,
  GlossaryTermPropertyMode,
  GlossaryTermWithProperties,
} from '../../../../utils/governance/glossary/GlossaryTermProperties.types';
import {
  buildPropertyDefinition,
  buildPropertySavePatch,
  EMPTY_PROPERTY_DRAFT,
  fromPropertyValues,
  getPropertyLabel,
  getTermPropertyNames,
  parseEnumValues,
  sanitizePropertyName,
  toImpactItems,
  toPropertyValues,
  validatePropertyDraft,
} from '../../../../utils/governance/glossary/GlossaryTermProperties.utils';
import { showErrorToast } from '../../../../utils/ToastUtils';
import GlossaryTermPropertyFields from './GlossaryTermPropertyFields';
import GlossaryTermPropertyImpactModal from './GlossaryTermPropertyImpactModal';

interface GlossaryTermPropertyModalProps {
  /** The glossary or term whose definitions or values change. */
  owner: GlossaryTermWithProperties;
  ownerType?: GlossaryPropertyOwnerType;
  mode: GlossaryTermPropertyMode;
  /** Name of the property being edited. */
  propertyName?: string;
  /** Whether the caller holds EditPropertyValues; without it the modal asks for no value. */
  canEditValues?: boolean;
  onClose: () => void;
}

const findEntry = (
  owner: GlossaryTermWithProperties,
  propertyName?: string
) => {
  const effective = owner.effectiveProperties?.find(
    (candidate) => candidate.property.name === propertyName
  );
  if (effective) {
    return effective;
  }
  const property = owner.propertyDefinitions?.find(
    (definition) => definition.name === propertyName
  );

  return property ? { property, values: [], references: undefined } : undefined;
};

const getInitialDraft = (
  owner: GlossaryTermWithProperties,
  mode: GlossaryTermPropertyMode,
  propertyName?: string
): GlossaryTermPropertyDraft => {
  const entry = mode === 'new' ? undefined : findEntry(owner, propertyName);
  if (!entry) {
    return EMPTY_PROPERTY_DRAFT;
  }
  const { property } = entry;

  return {
    displayName: property.displayName ?? property.name,
    datatype: property.datatype,
    enumValuesText: (property.enumValues ?? []).join(', '),
    entityTypes: property.entityTypes ?? [],
    value: fromPropertyValues(property, entry.values),
    description: property.description ?? '',
    required: Boolean(property.required),
    inheritable: property.inheritable !== false,
    multiValued: Boolean(property.multiValued),
  };
};

const getValueProperty = (
  draft: GlossaryTermPropertyDraft,
  existing: GlossaryTermProperty | undefined,
  isValueMode: boolean
) => ({
  datatype: existing?.datatype ?? draft.datatype,
  enumValues: isValueMode
    ? existing?.enumValues
    : parseEnumValues(draft.enumValuesText),
  multiValued: existing?.multiValued ?? draft.multiValued,
  entityTypes: isValueMode ? existing?.entityTypes : draft.entityTypes,
});

const getModalTexts = (
  t: TFunction,
  mode: GlossaryTermPropertyMode,
  isGlossary: boolean,
  owner: GlossaryTermWithProperties
) => {
  const term = getEntityName(owner);

  return {
    title: {
      new: t('label.add-property'),
      edit: t('label.edit-property'),
      value: t('label.edit-value'),
    }[mode],
    subtitle: {
      new: t(
        isGlossary
          ? 'message.glossary-property-add-subtitle'
          : 'message.glossary-term-property-add-subtitle',
        { term }
      ),
      edit: t('message.glossary-term-property-edit-subtitle'),
      value: t('message.glossary-term-property-value-subtitle', { term }),
    }[mode],
  };
};

const GlossaryTermPropertyModal = ({
  owner,
  ownerType = 'glossaryTerm',
  mode,
  propertyName,
  canEditValues = true,
  onClose,
}: GlossaryTermPropertyModalProps) => {
  const { t } = useTranslation();
  const updateActiveGlossary = useGlossaryStore(
    (state) => state.updateActiveGlossary
  );
  const { applyPatch, isSaving } = useGlossaryTermPropertyPatch(
    owner,
    ownerType,
    updateActiveGlossary
  );
  const [draft, setDraft] = useState(() =>
    getInitialDraft(owner, mode, propertyName)
  );
  const [errors, setErrors] = useState<GlossaryTermPropertyDraftErrors>({});
  const [impacts, setImpacts] = useState<GlossaryTermPropertyImpactItem[]>();
  const [isChecking, setIsChecking] = useState(false);

  const isGlossary = ownerType === 'glossary';
  const isNew = mode === 'new';
  const isValueMode = mode === 'value';
  const entry = useMemo(
    () => (isNew ? undefined : findEntry(owner, propertyName)),
    [isNew, owner, propertyName]
  );
  const existing = entry?.property;
  const takenNames = useMemo(() => getTermPropertyNames(owner), [owner]);
  const showValue = !isGlossary && canEditValues;
  const valueProperty = getValueProperty(draft, existing, isValueMode);
  const { datatype } = valueProperty;
  const isRequired = isValueMode ? Boolean(existing?.required) : draft.required;
  const nameValue =
    isValueMode && existing ? getPropertyLabel(existing) : draft.displayName;

  const updateDraft = (changes: Partial<GlossaryTermPropertyDraft>) =>
    setDraft((previous) => ({ ...previous, ...changes }));

  const { title, subtitle } = getModalTexts(t, mode, isGlossary, owner);
  const note = isNew
    ? t('message.glossary-term-property-type-locked-note')
    : undefined;

  const buildDefinition = () =>
    buildPropertyDefinition(
      {
        ...draft,
        datatype,
        multiValued: existing?.multiValued ?? draft.multiValued,
      },
      isGlossary
    );

  const save = async () => {
    const definition = buildDefinition();
    const values = showValue
      ? toPropertyValues(valueProperty, draft.value)
      : undefined;
    const saved = await applyPatch((current) =>
      buildPropertySavePatch({ current, mode, existing, definition, values })
    );
    if (saved) {
      onClose();
    }
  };

  const findImpacts = async (): Promise<GlossaryTermPropertyImpactItem[]> => {
    const turnsRequiredOn = draft.required && !existing?.required;
    const turnsInheritanceOff =
      !isGlossary && existing?.inheritable !== false && !draft.inheritable;
    if (isValueMode || !(turnsRequiredOn || turnsInheritanceOff)) {
      return [];
    }
    const impact = await getGlossaryPropertyImpact(
      ownerType,
      owner.id,
      existing?.name ?? sanitizePropertyName(draft.displayName)
    );

    return toImpactItems({
      impact,
      turnsRequiredOn,
      turnsInheritanceOff,
    });
  };

  const handleSubmit = async () => {
    const nextErrors = validatePropertyDraft({
      draft,
      mode,
      takenNames,
      existing,
      requiresValue: showValue && isRequired,
    });
    setErrors(nextErrors);
    if (!isEmpty(nextErrors)) {
      return;
    }

    setIsChecking(true);
    try {
      const found = await findImpacts();
      if (found.length > 0) {
        setImpacts(found);

        return;
      }
    } catch (error) {
      showErrorToast(error as AxiosError);

      return;
    } finally {
      setIsChecking(false);
    }
    await save();
  };

  const isBusy = isSaving || isChecking;

  return (
    <>
      <ModalOverlay
        isDismissable={!isBusy}
        isOpen={!impacts}
        onOpenChange={(isOpen) => !isOpen && !isBusy && onClose()}>
        <Modal>
          <Dialog
            showCloseButton
            dividers="scroll"
            title={title}
            width={520}
            onClose={onClose}>
            <Dialog.Content>
              <GlossaryTermPropertyFields
                draft={draft}
                errors={errors}
                isGlossary={isGlossary}
                isValueRequired={isRequired}
                mode={mode}
                nameValue={nameValue}
                note={note}
                references={entry?.references}
                showValue={showValue}
                subtitle={subtitle}
                valueLabel={t('label.value-for-this-term')}
                valueProperty={valueProperty}
                onChange={updateDraft}
              />
            </Dialog.Content>
            <Dialog.Footer>
              <Button
                color="secondary"
                data-testid="property-cancel"
                isDisabled={isBusy}
                onPress={onClose}>
                {t('label.cancel')}
              </Button>
              <Button
                data-testid="property-save"
                isLoading={isBusy}
                onPress={handleSubmit}>
                {isNew ? t('label.add-property') : t('label.save')}
              </Button>
            </Dialog.Footer>
          </Dialog>
        </Modal>
      </ModalOverlay>
      {impacts && (
        <GlossaryTermPropertyImpactModal
          isSaving={isSaving}
          items={impacts}
          onCancel={() => setImpacts(undefined)}
          onConfirm={save}
        />
      )}
    </>
  );
};

export default GlossaryTermPropertyModal;
