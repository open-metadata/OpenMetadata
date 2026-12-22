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
  FieldTypes,
  getField,
  HookForm,
  TextArea,
} from '@openmetadata/ui-core-components';
import {
  ArrowLeft,
  ArrowRight,
  Check,
} from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { pick } from 'lodash';
import { Fragment, useEffect, useRef, useState } from 'react';
import { useForm } from 'react-hook-form';
import { useTranslation } from 'react-i18next';
import {
  REGISTRY_ENTITY_TYPES,
  REGISTRY_RESOURCES,
} from '../../../constants/aiRegistryPermissions.constants';
import { usePermissionProvider } from '../../../context/PermissionProvider/PermissionProvider';
import { ApplicationType } from '../../../generated/api/ai/createAIApplication';
import { useRegistryCreateTypes } from '../../../hooks/governance/useRegistryCreateTypes';
import { useEntityPermissions } from '../../../hooks/useEntityPermissions/useEntityPermissions';
import { useEntityRules } from '../../../hooks/useEntityRules';
import {
  createRegistryAsset,
  patchRegistryAsset,
  RegistryAsset,
  RegistryAssetType,
  transitionRegistryAsset,
} from '../../../rest/aiRegistryAPI';
import { getDerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import { showErrorToast } from '../../../utils/ToastUtils';
import RegistryAssetField from './RegistryAssetField';
import {
  IDENTITY_FIELDS,
  REGISTRY_TYPE_LABELS,
  SKILL_GIT_FIELDS,
} from './RegistryAssetForm.constants';
import type {
  RegistryAssetFormProps,
  RegistryField,
  RegistryValues,
} from './RegistryAssetForm.types';
import {
  buildRegistryCreate,
  buildRegistryPatch,
  canEditRegistryField,
  canRequestRegistryReview,
  getRegistryFormDefaults,
  getRegistrySteps,
  hasRegistryEditAccess,
  hasRegistryReviewers,
  initialRegistryType,
  registryDefaultKind,
  registryFieldName,
  registryIsAgent,
  selectedDomainFqns,
} from './RegistryAssetForm.utils';
import RegistryIntakeDialog from './RegistryIntakeDialog';
import RegistryIntakeSummary from './RegistryIntakeSummary';
import RegistryPackageFields from './RegistryPackageFields';
import RegistrySkillSource from './RegistrySkillSource';

export default function RegistryAssetForm({
  asset,
  type: initialType,
  metadataOnly = false,
  onClose,
  onSaved,
}: RegistryAssetFormProps) {
  const { t } = useTranslation();
  const allowedTypes = useRegistryCreateTypes();
  const [type, setType] = useState<RegistryAssetType>(() =>
    initialRegistryType(initialType, allowedTypes)
  );
  const [step, setStep] = useState(0);
  const [created, setCreated] = useState<RegistryAsset>();
  const [reviewNote, setReviewNote] = useState('');
  const [busy, setBusy] = useState(false);
  const saving = useRef(false);
  const defaultKind = registryDefaultKind(type, asset);
  const form = useForm<RegistryValues>({
    defaultValues: {
      ...getRegistryFormDefaults(type, asset),
      assetKind: {
        id: defaultKind,
        label: t(`label.${REGISTRY_TYPE_LABELS[defaultKind]}`),
      },
    },
  });
  const { permissions: resourcePermissions, getEntityPermission } =
    usePermissionProvider();
  const canRequestReview = canRequestRegistryReview(
    type,
    getDerivedPermissionFlags(
      resourcePermissions[REGISTRY_RESOURCES[type]] ?? resourcePermissions.all
    )
  );
  const permissions = useEntityPermissions(
    REGISTRY_RESOURCES[type],
    { id: asset?.id ?? '' },
    { enabled: Boolean(asset), deleted: asset?.deleted }
  );
  const editable = asset
    ? hasRegistryEditAccess(type, permissions)
    : allowedTypes.includes(type);
  const kind = form.watch('assetKind') as { id: RegistryAssetType | 'agent' };
  const isAgent = registryIsAgent(type, kind.id, form.watch('applicationType'));
  const domainFqns = selectedDomainFqns({ domains: form.watch('domains') });
  const domainKey = domainFqns.join('\n');
  const previousDomainKey = useRef(domainKey);
  const requiresMatchingDomain = useEntityRules(REGISTRY_ENTITY_TYPES[type])
    .entityRules.requireDomainForDataProduct;
  // Data products are offered from the chosen domain, so a new domain needs a new choice.
  useEffect(() => {
    if (previousDomainKey.current !== domainKey) {
      previousDomainKey.current = domainKey;
      if (requiresMatchingDomain) {
        form.setValue('dataProducts', [], { shouldValidate: true });
      }
    }
  }, [domainKey, form, requiresMatchingDomain]);
  const steps = getRegistrySteps(type, isAgent, metadataOnly);
  const final = step === steps.length - 1;
  const current = steps[step];
  const kindOption = (id: RegistryAssetType | 'agent') => ({
    id,
    label: t(`label.${REGISTRY_TYPE_LABELS[id]}`),
  });
  const setKind = (selected: RegistryAssetType | 'agent') => {
    const next = selected === 'agent' ? 'aiApplication' : selected;
    if (!allowedTypes.includes(next)) {
      return;
    }
    if (next === type) {
      form.setValue('assetKind', kindOption(selected));
      if (selected === 'agent') {
        form.setValue('applicationType', {
          id: ApplicationType.Agent,
          label: ApplicationType.Agent,
        });
      } else if (isAgent) {
        form.setValue('applicationType', null);
      }

      return;
    }
    const common = Object.fromEntries(
      IDENTITY_FIELDS.map((field) => {
        const name = registryFieldName(field);

        return [name, form.getValues(name)];
      })
    );
    setType(next);
    form.reset({
      ...getRegistryFormDefaults(next),
      ...common,
      assetKind: kindOption(selected),
      ...(selected === 'agent'
        ? {
            applicationType: {
              id: ApplicationType.Agent,
              label: ApplicationType.Agent,
            },
          }
        : {}),
    });
  };
  const uploadMode = form.watch('uploadMode');
  const packageName = form.watch('uploadedPackageName');
  const needsPackage =
    current.label === 'source-and-usage' && uploadMode && !packageName;
  const nextStep = async () => {
    if (needsPackage) {
      return;
    }
    if (await form.trigger(current.fields.map(registryFieldName))) {
      setStep(step + 1);
    }
  };
  const finish = (saved: RegistryAsset) => {
    onSaved(type, saved);
    onClose();
  };
  const save = async (submit: boolean) => {
    if (saving.current || !editable || !final) {
      return;
    }
    saving.current = true;
    setBusy(true);
    try {
      const values = form.getValues();
      let saved: RegistryAsset;
      if (asset) {
        const patch = buildRegistryPatch(
          type,
          asset,
          metadataOnly
            ? pick(values, IDENTITY_FIELDS.map(registryFieldName))
            : values
        );
        saved = patch.length
          ? await patchRegistryAsset(type, asset.id, patch, asset.version)
          : asset;
      } else {
        saved =
          created ??
          (await createRegistryAsset(type, buildRegistryCreate(type, values)));
        setCreated(saved);
      }
      if (submit) {
        const access = getDerivedPermissionFlags(
          await getEntityPermission(REGISTRY_RESOURCES[type], saved.id),
          saved.deleted
        );
        if (!canRequestRegistryReview(type, access)) {
          showErrorToast(t('message.no-permission-for-action'));

          return;
        }
        saved = await transitionRegistryAsset(
          type,
          saved.id,
          'submitForReview',
          reviewNote,
          saved.version
        );
      }
      finish(saved);
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      saving.current = false;
      setBusy(false);
    }
  };
  const close = () => {
    if (!saving.current) {
      if (created) {
        finish(created);
      } else {
        onClose();
      }
    }
  };
  const kinds = allowedTypes.flatMap(
    (item): Array<RegistryAssetType | 'agent'> =>
      item === 'aiApplication' ? [item, 'agent'] : [item]
  );
  const hasReviewers = hasRegistryReviewers({
    reviewers: form.watch('reviewers'),
  });
  const summary = form.getValues();
  const allowSubmit = !asset && canRequestReview;
  const renderSaveActions = () => (
    <>
      {!created && (
        <Button
          color={asset ? 'primary' : 'secondary'}
          isDisabled={!editable || busy}
          onPress={() => save(false)}>
          {t(asset ? 'label.save' : 'label.save-as-draft')}
        </Button>
      )}
      {allowSubmit && (
        <Button
          iconLeading={Check}
          isDisabled={!editable || !hasReviewers}
          isLoading={busy}
          onPress={() => save(true)}>
          {t('label.submit-for-review')}
        </Button>
      )}
    </>
  );
  const renderFooter = () => (
    <>
      <Button
        className="tw:mr-auto"
        color="link-color"
        isDisabled={busy}
        onPress={close}>
        {t(created ? 'label.close' : 'label.cancel')}
      </Button>
      {step > 0 && !created && (
        <Button
          color="secondary"
          iconLeading={ArrowLeft}
          isDisabled={busy}
          onPress={() => setStep(step - 1)}>
          {t('label.back')}
        </Button>
      )}
      {final ? (
        renderSaveActions()
      ) : (
        <Button
          iconTrailing={ArrowRight}
          isDisabled={!editable || needsPackage}
          onPress={nextStep}>
          {t('label.continue-intake')}
        </Button>
      )}
    </>
  );
  const statusMessage = () => {
    if (!editable) {
      return t(
        permissions.isLoading && asset
          ? 'label.loading'
          : 'message.no-permission-for-action'
      );
    }
    if (created) {
      return t('message.registry-draft-saved');
    }
    if (final && allowSubmit && !hasReviewers) {
      return t('message.registry-reviewer-required');
    }

    return undefined;
  };
  const editDisabled = (field: RegistryField) =>
    !editable ||
    Boolean(asset && !canEditRegistryField(field, permissions)) ||
    Boolean(asset && field.path === 'applicationType' && kind.id === 'agent');
  const renderControl = (field: RegistryField) => {
    const disabled = editDisabled(field);
    if (field.path === 'source.type') {
      return (
        <RegistrySkillSource
          disabled={disabled}
          editing={Boolean(asset)}
          form={form}
        />
      );
    }
    if (field.kind === 'files' || field.kind === 'tools') {
      return (
        <RegistryPackageFields
          control={form.control}
          disabled={disabled}
          name={field.kind}
        />
      );
    }

    return (
      <RegistryAssetField
        disabled={disabled}
        domainFqns={domainFqns}
        field={field}
        type={type}
        onChoiceChange={
          !asset && field.path === 'applicationType'
            ? (key) =>
                form.setValue(
                  'assetKind',
                  kindOption(
                    key === ApplicationType.Agent ? 'agent' : 'aiApplication'
                  )
                )
            : undefined
        }
      />
    );
  };
  const renderAssetType = () =>
    getField({
      name: 'assetKind',
      type: FieldTypes.SELECT,
      label: t('label.asset-type'),
      props: {
        isDisabled: Boolean(asset),
        options: kinds.map(kindOption),
        onSelectionChange: (key) => {
          const selected = kinds.find((id) => id === key);
          if (selected) {
            setKind(selected);
          }
        },
      },
    });
  const sourceType = form.watch('source_type');
  const renderFields = () => (
    <div className="registry-intake-fields">
      {current.fields.map((field) => {
        const name = registryFieldName(field);
        if (!asset && field.path === 'reviewers') {
          return null;
        }
        if (
          SKILL_GIT_FIELDS.includes(field) &&
          (sourceType?.id === 'Git' || !summary[name] || uploadMode)
        ) {
          return null;
        }
        if (uploadMode && ['files', 'instructions'].includes(field.path)) {
          return null;
        }

        return (
          <Fragment key={field.path}>
            <div data-field={field.path} data-kind={field.kind}>
              {renderControl(field)}
            </div>
            {field.path === 'name' && (
              <div data-field="assetKind">{renderAssetType()}</div>
            )}
          </Fragment>
        );
      })}
    </div>
  );
  const message = statusMessage();

  const title = asset
    ? t('label.edit-entity', { entity: asset.displayName || asset.name })
    : t('label.register-ai-asset');
  const renderReview = () => {
    const skillRegistration = !asset && type === 'aiSkill';
    const reviewerField =
      !asset && !created
        ? IDENTITY_FIELDS.find((field) => field.path === 'reviewers')
        : undefined;
    const fields = steps
      .flatMap((item) => item.fields)
      .filter((field) => field !== reviewerField);

    return (
      <Box direction="col" gap={skillRegistration ? 0 : 1}>
        <RegistryIntakeSummary
          fields={fields}
          kind={isAgent ? 'agent' : type}
          skillRegistration={skillRegistration}
          values={summary}
        />
        {(allowSubmit || reviewerField) && (
          <div className="registry-intake-review-fields">
            {allowSubmit && (
              <TextArea
                className="registry-intake-note"
                hint={t('message.registry-review-note-hint')}
                isDisabled={busy}
                label={t('label.notes-for-the-reviewer')}
                placeholder={t('message.registry-review-note-placeholder')}
                rows={2}
                size="sm"
                value={reviewNote}
                onChange={setReviewNote}
              />
            )}
            {reviewerField && renderControl(reviewerField)}
          </div>
        )}
      </Box>
    );
  };

  return (
    <RegistryIntakeDialog
      busy={busy}
      footer={renderFooter()}
      message={message}
      registrationReview={allowSubmit}
      step={step}
      steps={steps.map((item) => item.label)}
      title={title}
      onClose={close}>
      <HookForm
        form={form}
        onSubmit={(event) => {
          event.preventDefault();
          if (!final) {
            void nextStep();
          }
        }}>
        {final ? renderReview() : renderFields()}
      </HookForm>
    </RegistryIntakeDialog>
  );
}
