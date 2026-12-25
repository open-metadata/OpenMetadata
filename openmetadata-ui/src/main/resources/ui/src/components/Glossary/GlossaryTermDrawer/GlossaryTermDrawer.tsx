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
import { useQuery } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { useCallback, useEffect, useMemo } from 'react';
import { useForm } from 'react-hook-form';
import { useTranslation } from 'react-i18next';
import { ERROR_MESSAGE } from '../../../constants/constants';
import { EntityType, TabSpecificField } from '../../../enums/entity.enum';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import {
  getGlossariesByName,
  getGlossaryTermByFQN,
} from '../../../rest/glossaryAPI';
import { getIsErrorMatch } from '../../../utils/APIUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { setCreateEntityFieldError } from '../../../utils/FormDrawerUtils';
import {
  getGlossaryEntries,
  getInheritableEntries,
} from '../../../utils/governance/glossary/GlossaryTermProperties.utils';
import { showErrorToast } from '../../../utils/ToastUtils';
import { useFormDrawerWithHook } from '../../common/atoms/drawer/useFormDrawer';
import { EntityAttachmentProvider } from '../../common/EntityDescription/EntityAttachmentProvider/EntityAttachmentProvider';
import Loader from '../../common/Loader/Loader';
import AddGlossaryTermForm from '../AddGlossaryTermForm/AddGlossaryTermForm.component';
import { GlossaryTermFormValues } from '../AddGlossaryTermForm/AddGlossaryTermForm.interface';
import {
  buildGlossaryTermSavePayload,
  getGlossaryTermFormValues,
  GLOSSARY_TERM_FORM_DEFAULTS,
} from '../AddGlossaryTermForm/AddGlossaryTermForm.utils';
import { GLOSSARY_FORM_DRAWER_WIDTH } from '../hooks/useGlossaryCreateDrawer';
import { useGlossaryTermIntakeForm } from '../hooks/useGlossaryTermIntakeForm';
import { GlossaryTermDrawerProps } from './GlossaryTermDrawer.types';

const GLOSSARY_TERM_FIELDS = [
  TabSpecificField.OWNERS,
  TabSpecificField.REVIEWERS,
  TabSpecificField.TAGS,
  TabSpecificField.RELATED_TERMS,
];

/** Add / edit glossary term drawer; opens on mount and reports every close via `onCancel`. */
const FORM_QUERY_KEY = 'glossary-term-form';

const GlossaryTermDrawer = ({
  canCreateProperty,
  editMode,
  glossaryTermFQN,
  glossaryFQN,
  onSave,
  onCancel,
}: GlossaryTermDrawerProps) => {
  const { t } = useTranslation();
  const { currentUser } = useApplicationStore();
  const termQuery = useQuery({
    queryKey: [FORM_QUERY_KEY, 'term', glossaryTermFQN],
    queryFn: () =>
      getGlossaryTermByFQN(glossaryTermFQN, { fields: GLOSSARY_TERM_FIELDS }),
    enabled: editMode,
    // Fresh on every open, and never refetched mid-edit.
    staleTime: Infinity,
    gcTime: 0,
  });
  const glossaryTerm = termQuery.data;
  // In create mode `glossaryTermFQN` is the parent; its inheritable properties show on the form.
  const parentQuery = useQuery({
    queryKey: [FORM_QUERY_KEY, 'parent-properties', glossaryTermFQN],
    queryFn: () =>
      getGlossaryTermByFQN(glossaryTermFQN, {
        fields: TabSpecificField.EFFECTIVE_PROPERTIES,
      }),
    enabled: !editMode && Boolean(glossaryTermFQN),
    staleTime: Infinity,
    gcTime: 0,
  });
  // A top-level term has no parent term, so it gets the glossary's definitions directly.
  const isTopLevel = !editMode && !glossaryTermFQN && Boolean(glossaryFQN);
  const glossaryQuery = useQuery({
    queryKey: [FORM_QUERY_KEY, 'glossary-properties', glossaryFQN],
    queryFn: () =>
      getGlossariesByName(glossaryFQN ?? '', {
        fields: TabSpecificField.PROPERTY_DEFINITIONS,
      }),
    enabled: isTopLevel,
    staleTime: Infinity,
    gcTime: 0,
  });
  const inheritedProperties = useMemo(() => {
    if (parentQuery.data) {
      return getInheritableEntries(parentQuery.data.effectiveProperties);
    }
    const glossary = glossaryQuery.data;

    return glossary
      ? getGlossaryEntries(
          {
            id: glossary.id,
            type: EntityType.GLOSSARY,
            name: glossary.name,
            displayName: glossary.displayName,
            fullyQualifiedName: glossary.fullyQualifiedName,
          },
          glossary.propertyDefinitions
        )
      : [];
  }, [parentQuery.data, glossaryQuery.data]);
  const termFormValues = useMemo(
    () => glossaryTerm && getGlossaryTermFormValues(glossaryTerm),
    [glossaryTerm]
  );
  const form = useForm<GlossaryTermFormValues>({
    defaultValues: GLOSSARY_TERM_FORM_DEFAULTS,
    values: termFormValues,
  });
  const intake = useGlossaryTermIntakeForm(editMode);

  useEffect(() => {
    const error = parentQuery.error ?? glossaryQuery.error;
    if (error) {
      showErrorToast(error as AxiosError);
    }
  }, [parentQuery.error, glossaryQuery.error]);

  useEffect(() => {
    if (termQuery.error) {
      showErrorToast(termQuery.error as AxiosError);
      // Saving an unloaded term would overwrite it with blank values.
      onCancel();
    }
  }, [termQuery.error, onCancel]);

  // Field errors show inline, others as a toast; rethrown to keep the drawer open.
  const mapSaveErrorToField = useCallback(
    (error: unknown, name: string) => {
      if (
        getIsErrorMatch(error as AxiosError, ERROR_MESSAGE.mutuallyExclusive)
      ) {
        // The server message names the conflicting tags, so it is shown as is.
        form.setError('tags', {
          type: 'server',
          message: (error as AxiosError<{ message?: string }>).response?.data
            ?.message,
        });

        return;
      }

      setCreateEntityFieldError(
        error,
        form,
        'name',
        t('server.entity-already-exist', {
          entity: t('label.glossary-term'),
          entityPlural: t('label.glossary-term-lowercase-plural'),
          name,
        }),
        editMode
          ? t('server.entity-updating-error', {
              entity: t('label.glossary-term-lowercase'),
            })
          : t('server.add-entity-error', {
              entity: t('label.glossary-term-lowercase'),
            })
      );
    },
    [editMode, form, t]
  );

  const handleSubmit = useCallback(
    async (values: GlossaryTermFormValues) => {
      try {
        await onSave(
          buildGlossaryTermSavePayload({
            values,
            editMode,
            glossaryTerm,
            currentUserId: currentUser?.id,
            customProperties: intake.customProperties,
            inheritedProperties,
          })
        );
      } catch (error) {
        mapSaveErrorToField(error, values.name);

        throw error;
      }
    },
    [
      currentUser?.id,
      editMode,
      glossaryTerm,
      inheritedProperties,
      intake.customProperties,
      mapSaveErrorToField,
      onSave,
    ]
  );

  const isTermLoading = editMode
    ? termQuery.isPending
    : parentQuery.isLoading || glossaryQuery.isLoading;
  const isLoading = isTermLoading || !intake.isLoaded;

  const { formDrawer } = useFormDrawerWithHook<GlossaryTermFormValues>({
    title: editMode
      ? t('label.edit-entity', { entity: t('label.glossary-term') })
      : t('label.add-entity', { entity: t('label.glossary-term') }),
    width: GLOSSARY_FORM_DRAWER_WIDTH,
    defaultOpen: true,
    closeOnEscape: false,
    className: 'tw:z-[20]',
    testId: 'glossary-term-drawer',
    submitTestId: 'save-glossary-term',
    cancelTestId: 'cancel-glossary-term',
    hookForm: form,
    form: (
      <EntityAttachmentProvider
        entityFqn={glossaryTermFQN}
        entityType={EntityType.GLOSSARY_TERM}>
        {isLoading ? (
          <Loader />
        ) : (
          <AddGlossaryTermForm
            canCreateProperty={canCreateProperty}
            editMode={editMode}
            form={form}
            glossaryTerm={glossaryTerm}
            inheritedProperties={inheritedProperties}
            intake={intake}
            parentName={getEntityName(parentQuery.data ?? glossaryQuery.data)}
            onSubmit={handleSubmit}
          />
        )}
      </EntityAttachmentProvider>
    ),
    onClose: onCancel,
    onSubmit: handleSubmit,
    loading: form.formState.isSubmitting,
    submitLoading: isLoading,
  });

  return formDrawer;
};

export default GlossaryTermDrawer;
