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
  Accordion,
  AccordionHeader,
  AccordionItem,
  AccordionPanel,
  Alert,
  Box,
  Button,
  FeaturedIcon,
  FieldTypes,
  getField,
  Grid,
  HookForm,
  TextArea,
  Typography,
} from '@openmetadata/ui-core-components';
import { CheckCircle } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import type { TFunction } from 'i18next';
import { pick } from 'lodash';
import { useRef, useState } from 'react';
import { useForm } from 'react-hook-form';
import { useTranslation } from 'react-i18next';
import { REGISTRY_RESOURCES } from '../../../constants/aiRegistryPermissions.constants';
import { usePermissionProvider } from '../../../context/PermissionProvider/PermissionProvider';
import { ApplicationType } from '../../../generated/api/ai/createAIApplication';
import { useRegistryCreateTypes } from '../../../hooks/governance/useRegistryCreateTypes';
import { useEntityPermissions } from '../../../hooks/useEntityPermissions/useEntityPermissions';
import {
  createRegistryAsset,
  getRegistryAsset,
  patchRegistryAsset,
  RegistryAsset,
  RegistryAssetType,
  transitionRegistryAsset,
} from '../../../rest/aiRegistryAPI';
import { getDerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import { showErrorToast } from '../../../utils/ToastUtils';
import ConfirmationModal from '../../Modals/ConfirmationModal/ConfirmationModal';
import RegistryAssetField from './RegistryAssetField';
import {
  IDENTITY_FIELDS,
  REGISTRY_TYPE_LABELS,
  REGISTRY_TYPE_STYLES,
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
  initialRegistryType,
  inlineTypeName,
  registryDefaultKind,
  registryFieldName,
  registryIsAgent,
  registryKindDefaults,
  registrySummaryValue,
  selectedDomainFqns,
  toRegistryId,
} from './RegistryAssetForm.utils';
import RegistryIntakeDialog from './RegistryIntakeDialog';
import RegistryIntakeFooter from './RegistryIntakeFooter';
import RegistryIntakeSummary from './RegistryIntakeSummary';
import RegistryPackageFields from './RegistryPackageFields';
import RegistryPromptVariables from './RegistryPromptVariables';
import RegistrySkillSource from './RegistrySkillSource';
import { useDomainScopedDataProducts } from './useRegistryReferences';

type Kind = RegistryAssetType | 'agent';

// These types are saved under their name alone, so a taken name can be caught on the first step.
const NAME_IS_FQN: Set<RegistryAssetType> = new Set([
  'aiApplication',
  'promptTemplate',
  'aiSkill',
]);

const registryDialogTitle = (
  t: TFunction,
  typeName: string,
  asset?: RegistryAsset
) =>
  asset
    ? t('label.edit-entity', { entity: asset.displayName || asset.name })
    : t('label.add-entity', { entity: inlineTypeName(typeName) });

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
  const [sent, setSent] = useState<RegistryAsset>();
  const [sendFailed, setSendFailed] = useState(false);
  const [discarding, setDiscarding] = useState(false);
  const [expanded, setExpanded] = useState<Set<string | number>>(new Set());
  const [reviewNote, setReviewNote] = useState('');
  const [busy, setBusy] = useState(false);
  const saving = useRef(false);
  const defaultKind = registryDefaultKind(type, asset, initialType);
  const kindOption = (id: Kind) => ({
    id,
    label: t(`label.${REGISTRY_TYPE_LABELS[id]}`),
    icon: REGISTRY_TYPE_STYLES[id].icon,
  });
  const form = useForm<RegistryValues>({
    // Re-checks a field as it changes once it has an error, so a fixed answer clears it.
    mode: 'onChange',
    defaultValues: {
      ...getRegistryFormDefaults(type, asset),
      assetKind: kindOption(defaultKind),
      ...registryKindDefaults(initialType),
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
  const kind = form.watch('assetKind') as { id: Kind };
  const isAgent = registryIsAgent(type, kind.id, form.watch('applicationType'));
  const domainFqns = selectedDomainFqns({ domains: form.watch('domains') });
  useDomainScopedDataProducts(form, type, domainFqns, permissions, asset);
  const steps = getRegistrySteps(type, isAgent, metadataOnly);
  const final = step === steps.length - 1;
  const current = steps[step];
  const shownKind: Kind = isAgent ? 'agent' : type;
  const typeName = t(`label.${REGISTRY_TYPE_LABELS[shownKind]}`);
  const allowSubmit = !asset && canRequestReview;
  const uploadMode = form.watch('uploadMode');
  const packageName = form.watch('uploadedPackageName');
  const displayName = form.watch('displayName');
  const { errors, isDirty } = form.formState;

  const setKind = (selected: Kind) => {
    const next = selected === 'agent' ? 'aiApplication' : selected;
    if (!allowedTypes.includes(next)) {
      return;
    }
    const agentType = {
      id: ApplicationType.Agent,
      label: ApplicationType.Agent,
    };
    if (next === type) {
      form.setValue('assetKind', kindOption(selected));
      if (selected === 'agent') {
        form.setValue('applicationType', agentType);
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
      ...(selected === 'agent' ? { applicationType: agentType } : {}),
    });
  };

  const stepFields = (index: number) => [
    ...steps[index].fields,
    ...(steps[index].more?.fields ?? []),
  ];
  const errorCount = stepFields(step).filter(
    (field) => errors[registryFieldName(field)]
  ).length;

  const nameTaken = async () => {
    if (asset || created || !NAME_IS_FQN.has(type)) {
      return false;
    }
    try {
      await getRegistryAsset(type, toRegistryId(displayName), 'id');

      return true;
    } catch {
      return false;
    }
  };

  const nextStep = async () => {
    if (current.label === 'skill' && uploadMode && !packageName) {
      return;
    }
    const valid = await form.trigger(stepFields(step).map(registryFieldName));
    const more = current.more;
    if (
      more &&
      more.fields.some(
        (field) => form.getFieldState(registryFieldName(field)).error
      )
    ) {
      setExpanded(new Set([...expanded, more.label]));
    }
    if (!valid) {
      return;
    }
    if (step === 0 && (await nameTaken())) {
      form.setError('displayName', {
        message: t('message.registry-name-taken'),
      });

      return;
    }
    setStep(step + 1);
  };

  const persist = async (values: RegistryValues) => {
    if (!asset) {
      const saved =
        created ??
        (await createRegistryAsset(
          type,
          buildRegistryCreate(type, {
            ...values,
            name: toRegistryId(values.displayName),
          })
        ));
      setCreated(saved);

      return saved;
    }
    const patch = buildRegistryPatch(
      type,
      asset,
      metadataOnly
        ? pick(values, IDENTITY_FIELDS.map(registryFieldName))
        : values
    );

    return patch.length
      ? patchRegistryAsset(type, asset.id, patch, asset.version)
      : asset;
  };

  const requestReview = async (saved: RegistryAsset) => {
    const access = getDerivedPermissionFlags(
      await getEntityPermission(REGISTRY_RESOURCES[type], saved.id),
      saved.deleted
    );
    if (!canRequestRegistryReview(type, access)) {
      showErrorToast(t('message.no-permission-for-action'));

      return;
    }
    const reviewed = await transitionRegistryAsset(
      type,
      saved.id,
      'submitForReview',
      reviewNote,
      saved.version
    );
    onSaved(type, reviewed);
    setSent(reviewed);
  };

  const save = async (submit: boolean) => {
    if (saving.current || !editable || !final) {
      return;
    }
    if (submit && !(await form.trigger('reviewers'))) {
      return;
    }
    saving.current = true;
    setBusy(true);
    setSendFailed(false);
    try {
      const saved = await persist(form.getValues());
      if (submit) {
        await requestReview(saved);
      } else {
        onSaved(type, saved);
        onClose();
      }
    } catch (error) {
      setSendFailed(submit);
      if (!submit) {
        showErrorToast(error as AxiosError);
      }
    } finally {
      saving.current = false;
      setBusy(false);
    }
  };

  const close = () => {
    if (saving.current) {
      return;
    }
    if (created && !sent) {
      onSaved(type, created);
    }
    if (!sent && !created && isDirty) {
      setDiscarding(true);
    } else {
      onClose();
    }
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
    if (field.kind === 'variables') {
      return <RegistryPromptVariables disabled={disabled} form={form} />;
    }

    return (
      <RegistryAssetField
        control={form.control}
        disabled={disabled}
        domainFqns={domainFqns}
        field={field}
        idHint={
          field.path === 'displayName'
            ? asset?.name ?? toRegistryId(displayName)
            : undefined
        }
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

  const kinds = allowedTypes.flatMap((item): Kind[] =>
    item === 'aiApplication' ? ['agent', item] : [item]
  );
  // Editing shows the asset's own type even when this user cannot create that type.
  const kindChoices: Kind[] = asset ? [defaultKind] : kinds;
  const renderAssetType = () =>
    getField({
      name: 'assetKind',
      type: FieldTypes.SELECT,
      label: t('label.asset-type'),
      props: {
        isDisabled: Boolean(asset || created),
        options: kindChoices.map(kindOption),
        onSelectionChange: (key) => {
          const selected = kinds.find((id) => id === key);
          if (selected) {
            setKind(selected);
          }
        },
      },
    });

  const shown = (field: RegistryField) =>
    !SKILL_GIT_FIELDS.includes(field) &&
    !(uploadMode && ['files', 'instructions'].includes(field.path));

  const renderGrid = (fields: RegistryField[]) => (
    <Grid colGap="4" rowGap="5">
      {step === 0 && <Grid.Item span={12}>{renderAssetType()}</Grid.Item>}
      {fields.filter(shown).map((field) => (
        <Grid.Item
          data-field={field.path}
          key={field.path}
          span={
            field.half || (step === 0 && field.path === 'displayName') ? 12 : 24
          }>
          {renderControl(field)}
        </Grid.Item>
      ))}
    </Grid>
  );

  const renderMore = () => {
    const more = current.more;
    if (!more) {
      return null;
    }
    const labels = more.fields
      .filter(shown)
      .map((field) => t(`label.${field.label}`))
      .join(', ');

    return (
      <Accordion
        expandedKeys={expanded}
        onExpandedChange={(keys) => setExpanded(new Set(keys))}>
        <AccordionItem id={more.label}>
          <AccordionHeader>
            <Box align="baseline" gap={2} wrap="wrap">
              <Typography size="text-sm" weight="semibold">
                {t(`label.${more.label}`)}
              </Typography>
              <Typography color="secondary" size="text-xs" weight="regular">
                {t('message.registry-optional-fields', { fields: labels })}
              </Typography>
            </Box>
          </AccordionHeader>
          <AccordionPanel>{renderGrid(more.fields)}</AccordionPanel>
        </AccordionItem>
      </Accordion>
    );
  };

  const reviewerField = IDENTITY_FIELDS.find(
    (field) => field.path === 'reviewers'
  ) as RegistryField;
  const renderReview = () => (
    <Box direction="col" gap={5}>
      {sendFailed && (
        <Alert title={t('message.registry-send-failed')} variant="error" />
      )}
      {(allowSubmit || asset) && (
        <RegistryAssetField
          control={form.control}
          disabled={editDisabled(reviewerField)}
          field={{ ...reviewerField, required: allowSubmit }}
          type={type}
        />
      )}
      {allowSubmit && (
        <TextArea
          isDisabled={busy}
          label={t('label.note-for-the-reviewers')}
          placeholder={t('message.registry-review-note-placeholder')}
          rows={2}
          value={reviewNote}
          onChange={setReviewNote}
        />
      )}
      <RegistryIntakeSummary
        steps={steps.slice(0, -1)}
        values={form.getValues()}
        onEdit={setStep}
      />
    </Box>
  );

  const renderSent = () => (
    <Box align="center" className="tw:py-6" direction="col" gap={4}>
      <FeaturedIcon
        color="success"
        icon={CheckCircle}
        size="lg"
        theme="light"
      />
      <Box align="center" direction="col" gap={1}>
        <Typography
          as="h3"
          className="not-prose tw:m-0"
          size="text-lg"
          weight="semibold">
          {t('label.sent-for-review')}
        </Typography>
        <Typography className="tw:text-center" color="secondary" size="text-sm">
          {t('message.registry-waiting-for-approval', {
            name: sent?.displayName || sent?.name,
            reviewers: registrySummaryValue(form.getValues('reviewers')),
          })}
        </Typography>
      </Box>
      <Box gap={3}>
        <Button
          color="secondary"
          onPress={() => {
            setSent(undefined);
            setCreated(undefined);
            setStep(0);
            setReviewNote('');
            form.reset({
              ...getRegistryFormDefaults(type),
              assetKind: kindOption(shownKind),
              ...registryKindDefaults(shownKind),
            });
          }}>
          {t('label.add-another')}
        </Button>
        <Button onPress={onClose}>
          {t('label.view-entity', { entity: inlineTypeName(typeName) })}
        </Button>
      </Box>
    </Box>
  );

  const blocked = Boolean(
    current.label === 'skill' && uploadMode && !packageName
  );
  const renderFooter = () => (
    <RegistryIntakeFooter
      busy={busy}
      errorCount={errorCount}
      next={
        final
          ? undefined
          : { disabled: !editable || blocked, onPress: nextStep }
      }
      save={
        final && !created
          ? {
              editing: Boolean(asset),
              disabled: !editable,
              onPress: () => save(false),
            }
          : undefined
      }
      submit={
        final && allowSubmit
          ? {
              failed: sendFailed,
              disabled: !editable,
              onPress: () => save(true),
            }
          : undefined
      }
      onBack={step > 0 && !created ? () => setStep(step - 1) : undefined}
    />
  );

  const renderForm = () => (
    <HookForm
      form={form}
      onSubmit={(event) => {
        event.preventDefault();
        if (!final) {
          void nextStep();
        }
      }}>
      {final ? (
        renderReview()
      ) : (
        <Box direction="col" gap={5}>
          {renderGrid(current.fields)}
          {renderMore()}
        </Box>
      )}
    </HookForm>
  );

  const view = sent
    ? { body: renderSent(), footer: undefined, steps: [] }
    : {
        body: renderForm(),
        footer: renderFooter(),
        steps: steps.map((item) => item.label),
      };

  return (
    <>
      <RegistryIntakeDialog
        busy={busy}
        footer={view.footer}
        kind={shownKind}
        step={step}
        steps={view.steps}
        title={registryDialogTitle(t, typeName, asset)}
        onClose={close}>
        {view.body}
      </RegistryIntakeDialog>
      <ConfirmationModal
        isDestructive
        bodyText={t('message.registry-discard-body')}
        cancelText={t('label.keep-editing')}
        confirmText={t('label.discard')}
        header={t('message.registry-discard-title', {
          type: inlineTypeName(typeName),
        })}
        visible={discarding}
        onCancel={() => setDiscarding(false)}
        onConfirm={onClose}
      />
    </>
  );
}
