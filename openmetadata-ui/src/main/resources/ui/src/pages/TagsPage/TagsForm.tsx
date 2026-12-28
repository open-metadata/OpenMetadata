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
  Avatar,
  Box,
  FieldProp,
  FormField,
  FormItemLabel,
  getField,
  Grid,
  HintText,
  HookForm,
  Toggle,
} from '@openmetadata/ui-core-components';
import { Users01 } from '@openmetadata/ui-core-components/icons';
import {
  Suspense,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useWatch } from 'react-hook-form';
import { useTranslation } from 'react-i18next';
import { EntityAttachmentProvider } from '../../components/common/EntityDescription/EntityAttachmentProvider/EntityAttachmentProvider';
import {
  AVAILABLE_ICONS,
  DEFAULT_TAG_ICON,
} from '../../components/common/IconPicker/IconPicker.constants';
import RichTextEditor from '../../components/common/RichTextEditor/RichTextEditor';
import {
  getPickerFieldProps,
  useDomainOptions,
  useUserTeamOptions,
} from '../../components/Glossary/hooks/useEntityReferenceOptions';
import { EntityType } from '../../enums/entity.enum';
import { CreateClassification } from '../../generated/api/classification/createClassification';
import { CreateTag } from '../../generated/api/classification/createTag';
import { Classification } from '../../generated/entity/classification/classification';
import { Tag } from '../../generated/entity/classification/tag';
import { EntityReference } from '../../generated/entity/type';
import { useEntityRules } from '../../hooks/useEntityRules';
import { getRandomColor } from '../../utils/ColorUtils';
import { getEntityName } from '../../utils/EntityNameUtils';
import tagClassBase from '../../utils/TagClassBase';
import {
  COLOR_FIELD,
  getDisabledField,
  getDisplayNameField,
  getDomainField,
  getIconField,
  getNameField,
  getOwnerField,
} from './tagFormFields';
import './TagsForm.less';
import {
  RenameFormProps,
  TagFormSelectItem,
  TagFormValues,
  TAG_FORM_DEFAULTS,
} from './TagsPage.interface';

const mapEntityReferenceToSelectItem = (
  ref: EntityReference
): TagFormSelectItem => ({
  id: ref.id,
  label: getEntityName(ref),
  supportingText: ref.fullyQualifiedName ?? ref.type,
  value: ref,
});

const mapOwnerToSelectItem = (ref: EntityReference): TagFormSelectItem => {
  const displayName = getEntityName(ref);
  const isTeam = ref.type === EntityType.TEAM;
  const { color, backgroundColor, character } = getRandomColor(displayName);

  return {
    id: ref.id,
    label: displayName,
    supportingText: ref.fullyQualifiedName ?? ref.type,
    icon: isTeam ? (
      <Avatar placeholderIcon={Users01} size="xs" />
    ) : (
      <Avatar
        initials={character}
        size="xs"
        style={{ color, backgroundColor }}
      />
    ),
    value: ref,
  };
};

const convertToTagFormValues = (
  entity: Classification | Tag
): Partial<TagFormValues> => ({
  ...entity,
  owners: (entity.owners ?? []).map(mapOwnerToSelectItem),
  domains: (entity.domains ?? []).map(mapEntityReferenceToSelectItem),
});

const toItemArray = (
  value: TagFormSelectItem | TagFormSelectItem[] | null | undefined
): TagFormSelectItem[] => {
  if (!value) {
    return [];
  }

  return Array.isArray(value) ? value : [value];
};

const resolveOwnerSelection = (
  previousItems: TagFormSelectItem[],
  nextItems: TagFormSelectItem[],
  canAddMultipleTeamOwner: boolean
): TagFormSelectItem[] => {
  if (canAddMultipleTeamOwner || nextItems.length <= previousItems.length) {
    return nextItems;
  }

  const addedItem = nextItems.find(
    (item) => !previousItems.some((prevItem) => prevItem.id === item.id)
  );

  if (!addedItem) {
    return nextItems;
  }

  const addedType = (addedItem.value as EntityReference).type;

  if (addedType === EntityType.TEAM) {
    return [addedItem];
  }

  if (addedType === EntityType.USER) {
    return nextItems.filter(
      (item) => (item.value as EntityReference).type !== EntityType.TEAM
    );
  }

  return nextItems;
};

const TagsForm = ({
  form,
  submitRef,
  initialValues,
  onSubmit,
  showMutuallyExclusive = false,
  isSystemTag,
  permissions,
  isClassification,
  isEditing = false,
  isTier = false,
  isParentAutoClassificationEnabled = false,
}: RenameFormProps) => {
  const { t } = useTranslation();
  const { entityRules } = useEntityRules(EntityType.CLASSIFICATION);
  const ownersPicker = useUserTeamOptions();
  const domainsPicker = useDomainOptions();
  const [descriptionEditorKey, setDescriptionEditorKey] = useState(0);

  const selectedColor = useWatch({
    control: form.control,
    name: 'style.color',
  });

  const ownersValue = useWatch({
    control: form.control,
    name: 'owners',
  });
  const previousOwnersRef = useRef<TagFormSelectItem[]>([]);

  useEffect(() => {
    const nextItems = toItemArray(ownersValue);
    const corrected = resolveOwnerSelection(
      previousOwnersRef.current,
      nextItems,
      entityRules.canAddMultipleTeamOwner
    );

    previousOwnersRef.current = corrected;

    if (corrected !== nextItems) {
      form.setValue('owners', corrected, { shouldDirty: true });
    }
  }, [ownersValue, entityRules.canAddMultipleTeamOwner, form]);

  useEffect(() => {
    let resetOwners: TagFormSelectItem[] = [];
    if (initialValues) {
      const formValues = convertToTagFormValues(initialValues) as TagFormValues;
      resetOwners = formValues.owners ?? [];
      form.reset(formValues);
    } else {
      form.reset(TAG_FORM_DEFAULTS);
    }
    previousOwnersRef.current = resetOwners;
  }, [initialValues, form]);

  useEffect(() => {
    if (form.formState.isSubmitSuccessful) {
      setDescriptionEditorKey((prev) => prev + 1);
    }
  }, [form.formState.isSubmitSuccessful]);

  const disableNameField = useMemo(
    () => isEditing && isSystemTag,
    [isEditing, isSystemTag]
  );

  const disableDisplayNameField = useMemo(
    () =>
      isEditing
        ? !(permissions?.editDisplayName || permissions?.editAll)
        : !(permissions?.createTags || isClassification),
    [isEditing, isClassification, permissions]
  );

  const disableDescriptionField = useMemo(
    () =>
      isEditing
        ? !(permissions?.editDescription || permissions?.editAll)
        : !(permissions?.createTags || isClassification),
    [isEditing, isClassification, permissions]
  );

  const disableDisabledField = useMemo(
    () =>
      isEditing
        ? !permissions?.editAll
        : !(permissions?.createTags || isClassification),
    [isEditing, isClassification, permissions]
  );

  // The server keeps a classification's original value on update, so the toggle is create-only.
  const disableMutuallyExclusiveField = isEditing || !isClassification;

  const iconOptions = useMemo(
    () =>
      [
        DEFAULT_TAG_ICON,
        ...AVAILABLE_ICONS.filter(
          (icon) => icon.name !== DEFAULT_TAG_ICON.name
        ),
      ].map((icon) => ({
        id: icon.name,
        icon: icon.component,
        label: icon.name,
        value: icon.name,
      })),
    []
  );

  const handleSave = useCallback(
    async (formData: TagFormValues) => {
      const { id: _id, ...rest } = formData;
      const owners = toItemArray(rest.owners).map(
        (item) => item.value as EntityReference
      );
      const domainItems = toItemArray(rest.domains);

      let domainsData;
      if (domainItems.length > 0) {
        if (isEditing) {
          domainsData = domainItems.map(
            (item) => item.value as EntityReference
          );
        } else {
          domainsData = domainItems
            .map((item) => {
              const ref = item.value as EntityReference;

              return ref.fullyQualifiedName ?? ref.name;
            })
            .filter(Boolean);
        }
      }

      const submitData = {
        ...rest,
        owners: owners.length ? owners : undefined,
        domains: domainsData,
      } as CreateClassification | CreateTag;

      try {
        await onSubmit(submitData);
      } catch {
        // Parent will handle the error
      }
    },
    [onSubmit, isEditing]
  );

  useEffect(() => {
    if (submitRef) {
      submitRef.current = () => void form.handleSubmit(handleSave)();
    }
  }, [form, handleSave, submitRef]);

  const nameField = useMemo(() => {
    const field = getNameField(disableNameField || false, t);

    return {
      ...field,
      label: t(field.label as string),
      placeholder: t(field.placeholder ?? ''),
    };
  }, [t, disableNameField]);

  const displayNameField = useMemo(() => {
    const field = getDisplayNameField(disableDisplayNameField);

    return {
      ...field,
      label: t(field.label as string),
      placeholder: t(field.placeholder ?? ''),
    };
  }, [t, disableDisplayNameField]);

  const iconField = useMemo(
    () => getIconField(t, selectedColor, iconOptions as TagFormSelectItem[]),
    [t, selectedColor, iconOptions]
  );

  const colorField = useMemo(
    () => ({
      ...COLOR_FIELD,
      label: t('label.color'),
    }),
    [t]
  );

  const ownerField = useMemo(
    (): FieldProp => ({
      ...getOwnerField({
        canAddMultipleUserOwners: entityRules.canAddMultipleUserOwners,
        pickerProps: getPickerFieldProps(ownersPicker, t('label.owner-plural')),
      }),
      label: t('label.owner-plural'),
    }),
    [t, entityRules.canAddMultipleUserOwners, ownersPicker]
  );

  const domainField = useMemo(
    (): FieldProp => ({
      ...getDomainField({
        canAddMultipleDomains: entityRules.canAddMultipleDomains,
        pickerProps: getPickerFieldProps(
          domainsPicker,
          t('label.domain-plural')
        ),
      }),
      label: t('label.domain-plural'),
    }),
    [t, entityRules.canAddMultipleDomains, domainsPicker]
  );

  const disabledField = useMemo(() => {
    const field = getDisabledField({
      disabled: disableDisabledField,
    });

    return {
      ...field,
      label: t(field.label as string),
    };
  }, [t, initialValues, disableDisabledField]);

  const mutuallyExclusiveLabel = useMemo(
    () => t('label.mutually-exclusive'),
    [t]
  );

  const autoClassificationComponent = useMemo(
    () =>
      tagClassBase.getAutoClassificationComponent(
        isClassification || false,
        isParentAutoClassificationEnabled
      ),
    [isClassification, isParentAutoClassificationEnabled]
  );

  return (
    <EntityAttachmentProvider
      entityFqn={initialValues?.fullyQualifiedName}
      entityType={
        isClassification ? EntityType.CLASSIFICATION : EntityType.TAG
      }>
      <HookForm
        className="tags-form tw:flex tw:flex-col tw:gap-6"
        data-testid="tags-form"
        form={form}
        onSubmit={form.handleSubmit(handleSave)}>
        <Box direction="col" gap={6}>
          <Grid colGap="4">
            <Grid.Item span={12}>{getField(nameField)}</Grid.Item>
            <Grid.Item span={12}>{getField(displayNameField)}</Grid.Item>
          </Grid>

          {!isClassification && (
            <Box align="start" gap={4}>
              <div className="tw:min-w-[40px] tw:basis-[10%] tw:flex-[0_0_10%]">
                {getField(iconField)}
              </div>
              <div className="tw:min-w-0 tw:basis-[90%] tw:flex-[0_0_90%]">
                {getField(colorField)}
              </div>
            </Box>
          )}

          <FormField
            control={form.control}
            name="description"
            rules={{
              required: t('label.field-required', {
                field: t('label.description'),
              }),
            }}>
            {({ field, fieldState }) => (
              <Box
                aria-invalid={fieldState.invalid || undefined}
                className="tw:gap-1.5"
                direction="col">
                <FormItemLabel required label={t('label.description')} />
                <RichTextEditor
                  className="description-text-area new-form-style"
                  initialValue={initialValues?.description ?? ''}
                  key={descriptionEditorKey}
                  readonly={disableDescriptionField}
                  onTextChange={field.onChange}
                />
                {fieldState.error?.message && (
                  <HintText isInvalid>{fieldState.error.message}</HintText>
                )}
              </Box>
            )}
          </FormField>

          {isSystemTag && !isTier && <div>{getField(disabledField)}</div>}

          {showMutuallyExclusive && (
            <FormField control={form.control} name="mutuallyExclusive">
              {({ field }) => (
                <Box align="center" direction="row" gap={2}>
                  <Toggle
                    aria-label={mutuallyExclusiveLabel}
                    data-testid="mutually-exclusive-button"
                    isDisabled={disableMutuallyExclusiveField}
                    isSelected={field.value ?? false}
                    onBlur={field.onBlur}
                    onChange={field.onChange}
                  />
                  <FormItemLabel label={mutuallyExclusiveLabel} />
                </Box>
              )}
            </FormField>
          )}
          {getField(ownerField)}
          {getField(domainField)}
          {autoClassificationComponent && (
            <Suspense fallback={null}>{autoClassificationComponent}</Suspense>
          )}
        </Box>
      </HookForm>
    </EntityAttachmentProvider>
  );
};

export default TagsForm;
