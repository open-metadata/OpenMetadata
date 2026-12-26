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
import { FieldTypes, type FieldProp } from '@openmetadata/ui-core-components';
import { compare } from 'fast-json-patch';
import { t } from 'i18next';
import {
  cloneDeep,
  get,
  isEqual,
  kebabCase,
  maxBy,
  set,
  startCase,
  unset,
} from 'lodash';
import { ENTITY_NAME_REGEX } from '../../../constants/regex.constants';
import type { DataAssetRuleValidation } from '../../../context/RuleEnforcementProvider/RuleEnforcementProvider.interface';
import { EntityType } from '../../../enums/entity.enum';
import {
  AIComplianceRecord,
  ApplicationType,
  ComplianceFramework,
  ComplianceRecordStatus,
} from '../../../generated/api/ai/createAIApplication';
import type { TemplateVariable } from '../../../generated/entity/ai/promptTemplate';
import { Operation } from '../../../generated/entity/policies/policy';
import type { EntityReference } from '../../../generated/type/entityReference';
import type {
  RegistryAsset,
  RegistryAssetType,
} from '../../../rest/aiRegistryAPI';
import { getDomainFqnsWithAncestors } from '../../../utils/DomainFilterUtils';
import type { DerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import {
  EU_ASSESSMENT_PATH,
  IDENTITY_FIELDS,
  REGISTRY_CONFIGURATION,
  REGISTRY_STEP_LAYOUT,
} from './RegistryAssetForm.constants';
import type {
  RegistryField,
  RegistryOption,
  RegistryStep,
  RegistryValues,
} from './RegistryAssetForm.types';
import type { useRegistryReferences } from './useRegistryReferences';

export const registryFieldName = (field: RegistryField) =>
  field.path.replaceAll('.', '_');

export const referenceOption = (entity: EntityReference): RegistryOption => ({
  id: entity.id,
  label: entity.displayName || entity.name || entity.fullyQualifiedName,
  supportingText: entity.fullyQualifiedName,
  value: entity,
});

const allFields = (type: RegistryAssetType) => [
  ...IDENTITY_FIELDS,
  ...REGISTRY_CONFIGURATION[type],
];

// Enum values read as words: "StreamableHTTP" becomes "Streamable HTTP", "BaseModel" "Base model".
export const humanizeChoice = (value: string) =>
  startCase(value)
    .split(' ')
    .map((word, index) =>
      index === 0 || word === word.toUpperCase() ? word : word.toLowerCase()
    )
    .join(' ');

export const registryChoiceLabel = (field: RegistryField, id: string) =>
  field.kind === 'flags'
    ? t(`label.eu-risk-${kebabCase(id)}`)
    : humanizeChoice(id);

const choice = (value: string) => ({ id: value, label: humanizeChoice(value) });

const euAssessment = (
  asset: object | undefined
): AIComplianceRecord | undefined => {
  const records: AIComplianceRecord[] = get(asset, EU_ASSESSMENT_PATH) ?? [];

  return maxBy(
    records.filter(
      (record) => record.framework === ComplianceFramework.EUAIAct
    ),
    (record) => record.assessedAt ?? 0
  );
};

const readField = (field: RegistryField, asset?: RegistryAsset) =>
  get(field.euAssessment ? euAssessment(asset) : asset, field.path);

const reconcileFlags = (
  previous: Record<string, boolean> = {},
  selected: Record<string, boolean> = {},
  choices: string[] = []
) => {
  const next = { ...previous, ...selected };
  for (const key of choices) {
    if (previous[key] && !selected[key]) {
      next[key] = false;
    }
  }

  return Object.keys(next).length ? next : undefined;
};

const writeField = (asset: object, field: RegistryField, input: unknown) => {
  let target = asset;
  if (field.euAssessment) {
    const existing = euAssessment(asset);
    if (!existing && input === undefined) {
      return;
    }
    const record = existing ?? {
      framework: ComplianceFramework.EUAIAct,
      status: ComplianceRecordStatus.UnderReview,
    };
    if (!existing) {
      set(asset, EU_ASSESSMENT_PATH, [
        ...(get(asset, EU_ASSESSMENT_PATH) ?? []),
        record,
      ]);
    }
    target = record;
  }
  const value =
    field.kind === 'flags'
      ? reconcileFlags(
          get(target, field.path),
          input as Record<string, boolean> | undefined,
          field.choices
        )
      : input;
  if (value === undefined) {
    unset(target, field.path);
  } else {
    set(target, field.path, value);
  }
};

// Lists of objects the form edits as they are saved.
const LIST_KINDS = new Set<RegistryField['kind']>([
  'files',
  'tools',
  'variables',
]);

const collectionDefault = (
  field: RegistryField,
  value: ReturnType<typeof readField>
): RegistryValues[string] => {
  const items = Array.isArray(value) ? value : [];
  switch (field.kind) {
    case 'flags':
      return (field.choices ?? [])
        .filter((key) => value?.[key])
        .map((id) => ({ id, label: t(`label.eu-risk-${kebabCase(id)}`) }));
    case 'choices':
    case 'lines':
      return items.map(choice);
    case 'references':
      return items.map(referenceOption);
    default:
      return LIST_KINDS.has(field.kind) ? items : value ?? '';
  }
};

const fieldDefault = (
  field: RegistryField,
  asset?: RegistryAsset
): RegistryValues[string] => {
  const value = readField(field, asset);
  if (field.kind === 'reference') {
    return value ? referenceOption(value) : null;
  }
  if (field.kind === 'choice') {
    return value ? choice(value) : null;
  }
  if (field.kind === 'boolean') {
    return value;
  }

  return collectionDefault(field, value);
};

export function getRegistryFormDefaults(
  type: RegistryAssetType,
  asset?: RegistryAsset
): RegistryValues {
  const values: RegistryValues = Object.fromEntries(
    allFields(type).map((field) => [
      registryFieldName(field),
      field.defaultChoice && !get(asset, field.path)
        ? choice(field.defaultChoice)
        : fieldDefault(field, asset),
    ])
  );

  // The form edits one name; an asset saved without a display name shows its ID there.
  return { ...values, displayName: values.displayName || asset?.name || '' };
}

// The ID the server stores for a new asset, made from the name people type.
export const toRegistryId = (name: unknown) =>
  typeof name === 'string'
    ? name
        .trim()
        .toLowerCase()
        .replace(/[^a-z0-9-]+/g, '_')
        .replace(/^[_-]+|[_-]+$/g, '')
    : '';

const isOption = (item: unknown): item is RegistryOption =>
  typeof item === 'object' &&
  item !== null &&
  'id' in item &&
  typeof item.id === 'string';

const serializeText = (field: RegistryField, value: string) => {
  if (!value.trim()) {
    return undefined;
  }
  if (field.kind === 'lines') {
    return value
      .split('\n')
      .map((line) => line.trim())
      .filter(Boolean);
  }
  if (field.kind === 'integer') {
    return Number(value);
  }

  return field.kind === 'paragraph' ? value : value.trim();
};

const toWireValue = (
  field: RegistryField,
  value: unknown,
  creating: boolean
) => {
  const serializeOption = (option: RegistryOption) => {
    if (!option.value) {
      return option.id;
    }

    return creating && field.createAsFqn
      ? option.value.fullyQualifiedName
      : option.value;
  };
  if (field.kind === 'flags' && Array.isArray(value)) {
    return value.length
      ? Object.fromEntries(
          value.filter(isOption).map((item) => [item.id, true])
        )
      : undefined;
  }
  if (Array.isArray(value)) {
    return value.length
      ? value.map((item) =>
          isOption(item) && field.kind !== 'tools' && field.kind !== 'files'
            ? serializeOption(item)
            : item
        )
      : undefined;
  }
  if (isOption(value)) {
    return serializeOption(value);
  }
  if (typeof value === 'string') {
    return serializeText(field, value);
  }

  return value ?? undefined;
};

export const buildRegistryCreate = (
  type: RegistryAssetType,
  values: RegistryValues
): Record<string, unknown> => {
  const payload = {};
  for (const field of allFields(type)) {
    const value = toWireValue(field, values[registryFieldName(field)], true);
    if (value !== undefined) {
      writeField(payload, field, value);
    }
  }

  return payload;
};

export const buildRegistryPatch = (
  type: RegistryAssetType,
  asset: RegistryAsset,
  values: RegistryValues
) => {
  const originalValues = getRegistryFormDefaults(type, asset);
  const updated = cloneDeep(asset);
  for (const field of allFields(type)) {
    const key = registryFieldName(field);
    if (
      field.immutable ||
      !(key in values) ||
      isEqual(values[key], originalValues[key])
    ) {
      continue;
    }
    const value = toWireValue(field, values[key], false);
    writeField(updated, field, value);
  }

  if (
    type === 'aiSkill' &&
    'source' in updated &&
    updated.source &&
    !updated.source.type
  ) {
    set(updated, 'source.type', 'Managed');
  }

  return compare(asset, updated);
};

export const canEditRegistryField = (
  field: RegistryField,
  permissions: DerivedPermissionFlags
): boolean => {
  if (field.immutable) {
    return false;
  }
  switch (field.path) {
    case 'displayName':
      return permissions.canEditDisplayName;
    case 'description':
      return permissions.canEditDescription;
    case 'owners':
      return permissions.canEditOwners;
    case 'domains':
      return permissions.canEditDomains;
    case 'reviewers':
      return permissions.can(Operation.EditReviewers);
    default:
      return permissions.canEditAll;
  }
};

export const hasRegistryEditAccess = (
  type: RegistryAssetType,
  permissions: DerivedPermissionFlags
) => allFields(type).some((field) => canEditRegistryField(field, permissions));

const fieldsAt = (type: RegistryAssetType, paths: string[]) =>
  paths.flatMap((path) => {
    const field = REGISTRY_CONFIGURATION[type].find(
      (item) => item.path === path
    );

    return field ? [field] : [];
  });

export const getRegistrySteps = (
  type: RegistryAssetType,
  isAgent: boolean,
  metadataOnly = false
): RegistryStep[] => {
  const identity = IDENTITY_FIELDS.filter(
    (field) => field.path !== 'name' && field.path !== 'reviewers'
  );
  const applicationType =
    type === 'aiApplication' && !isAgent
      ? fieldsAt(type, ['applicationType'])
      : [];
  const basics: RegistryStep = {
    label: 'basics',
    fields: [identity[0], ...applicationType, ...identity.slice(1)],
  };
  const review: RegistryStep = {
    label: 'review',
    fields: IDENTITY_FIELDS.filter((field) => field.path === 'reviewers'),
  };
  const configuration = metadataOnly
    ? []
    : REGISTRY_STEP_LAYOUT[type].map(({ label, paths, more }) => ({
        label,
        fields: fieldsAt(type, paths),
        more: more && { label: more.label, fields: fieldsAt(type, more.paths) },
      }));

  return [basics, ...configuration, review];
};

export const registrySummaryValue = (value: unknown): string => {
  if (Array.isArray(value)) {
    return value.map(registrySummaryValue).filter(Boolean).join(', ');
  }
  if (isOption(value)) {
    return value.label ?? value.id;
  }
  if (value && typeof value === 'object') {
    return String(get(value, 'path') ?? get(value, 'name') ?? '');
  }

  return typeof value === 'string' || typeof value === 'number'
    ? String(value)
    : '';
};

export const initialRegistryType = (
  type: RegistryAssetType | 'agent' | undefined,
  allowedTypes: RegistryAssetType[]
) =>
  type === 'agent'
    ? 'aiApplication'
    : type ?? allowedTypes[0] ?? 'aiApplication';

const isAgentAsset = (asset?: RegistryAsset) =>
  asset !== undefined &&
  'applicationType' in asset &&
  asset.applicationType === 'Agent';

export const registryDefaultKind = (
  type: RegistryAssetType,
  asset?: RegistryAsset,
  initialType?: RegistryAssetType | 'agent'
) => (initialType === 'agent' || isAgentAsset(asset) ? 'agent' : type);

// An agent is an AI Application whose application type is Agent.
export const registryKindDefaults = (kind?: RegistryAssetType | 'agent') =>
  kind === 'agent'
    ? {
        applicationType: {
          id: ApplicationType.Agent,
          label: ApplicationType.Agent,
        },
      }
    : {};
export const registryIsAgent = (
  type: RegistryAssetType,
  kind: string,
  applicationType: unknown
) =>
  type === 'aiApplication' &&
  (kind === 'agent' ||
    (isOption(applicationType) && applicationType.id === 'Agent'));
export const hasRegistryReviewers = (values: RegistryValues) =>
  Array.isArray(values.reviewers) && values.reviewers.length > 0;

const selectedReferences = (value: unknown): EntityReference[] =>
  Array.isArray(value)
    ? value.flatMap((item) =>
        isOption(item) && item.value ? [item.value as EntityReference] : []
      )
    : [];

export const selectedDomainFqns = (values: RegistryValues): string[] =>
  selectedReferences(values.domains).flatMap(
    ({ fullyQualifiedName }) => fullyQualifiedName ?? []
  );

/** A domain's data products also accept assets that move into one of its subdomains. */
export const keepsDataProducts = (before: string[], after: string[]) => {
  const reachable = getDomainFqnsWithAncestors(after);

  return before.length > 0 && before.every((fqn) => reachable.includes(fqn));
};

type AssignmentCheck = (
  selected: EntityReference[],
  rules: DataAssetRuleValidation,
  domainFqns: string[]
) => string | undefined;

const ASSIGNMENT_CHECKS: Record<string, AssignmentCheck> = {
  owners: (selected, rules) =>
    !rules.canAddMultipleTeamOwner &&
    selected.length > 1 &&
    selected.some(({ type }) => type === EntityType.TEAM)
      ? 'message.owner-multiple-users-or-single-team'
      : undefined,
  domains: (selected, rules) =>
    !rules.canAddMultipleDomains && selected.length > 1
      ? 'message.select-only-one-domain'
      : undefined,
  dataProducts: (selected, rules, domainFqns) =>
    rules.requireDomainForDataProduct && selected.length && !domainFqns.length
      ? 'message.select-domain-to-add-data-product'
      : undefined,
};

/** The message key of the server's assignment rule that a selection breaks. */
export const brokenAssignmentRule = (
  field: RegistryField,
  value: unknown,
  rules: DataAssetRuleValidation,
  domainFqns: string[]
): string | undefined =>
  ASSIGNMENT_CHECKS[field.path]?.(selectedReferences(value), rules, domainFqns);

/** Whoever may edit some attribute may ask for a review: the reviewers still decide. */
export const canRequestRegistryReview = (
  type: RegistryAssetType,
  permissions: DerivedPermissionFlags
) => {
  // EditAll covers the status unless a policy denies it by name.
  const statusDenied = permissions.canEditAll && !permissions.canEditStatus;
  const editsSomething =
    [
      permissions.canEditStatus,
      permissions.canEditTags,
      permissions.canEditGlossaryTerms,
      permissions.canEditTier,
      permissions.canEditCustomFields,
      permissions.can(Operation.EditCertification),
    ].some(Boolean) || hasRegistryEditAccess(type, permissions);

  return editsSomething && !statusDenied;
};

export const getRegistryLifecycle = (
  type: RegistryAssetType,
  asset: RegistryAsset,
  permissions: DerivedPermissionFlags
) => {
  const stage = get(asset, 'entityStatus');
  const reviewers = get(asset, 'reviewers');
  const legacy =
    get(asset, 'governanceMetadata.registrationStatus') ??
    get(asset, 'governanceStatus');
  const status = stage && stage !== 'Unprocessed' ? stage : legacy;
  const inReview = ['In Review', 'PendingApproval', 'PendingReview'].includes(
    status ?? ''
  );
  const canSubmit =
    canRequestRegistryReview(type, permissions) &&
    [
      undefined,
      'Draft',
      'Rejected',
      'Registered',
      'Unregistered',
      'Unauthorized',
    ].includes(status);
  const missingReviewer = canSubmit && !reviewers?.length;

  return { inReview, canSubmit, missingReviewer };
};

const PROMPT_VARIABLE = /\{\{\s*([A-Za-z_][\w.-]*)\s*\}\}/g;

/**
 * The variables the prompt uses, in order, keeping what people already
 * filled in for each. Returns `current` itself when nothing changed.
 */
export const syncPromptVariables = (
  content: unknown,
  current: TemplateVariable[]
): TemplateVariable[] => {
  const names = [
    ...new Set(
      [...String(content ?? '').matchAll(PROMPT_VARIABLE)].map(
        ([, name]) => name
      )
    ),
  ];
  const same =
    names.length === current.length &&
    names.every((name, index) => current[index].name === name);

  return same
    ? current
    : names.map(
        (name) =>
          current.find((item) => item.name === name) ?? {
            name,
            required: true,
          }
      );
};

/** A type name for use mid-sentence: "LLM Model" reads "LLM model". */
export const inlineTypeName = (name: string) =>
  name
    .split(' ')
    .map((word) => (word === word.toUpperCase() ? word : word.toLowerCase()))
    .join(' ');

const MAX_INTEGER = 2_147_483_647;
const MAX_NAME_LENGTH = 256;

/** Why the typed name cannot be saved, or undefined when it can. */
export const validateRegistryName = (value: unknown) => {
  const id = toRegistryId(value);
  if (!id) {
    return t('label.field-required', { field: t('label.name') });
  }

  return ENTITY_NAME_REGEX.test(id) && id.length <= MAX_NAME_LENGTH
    ? undefined
    : t('message.entity-name-validation');
};

const validateInteger = (field: RegistryField) => (value: unknown) => {
  if (value == null || value === '') {
    return true;
  }
  const number = Number(value);
  const min = field.path === 'scopeAndDeployment.affectedUserCount' ? 0 : 1;

  return (
    (Number.isInteger(number) && number >= min && number <= MAX_INTEGER) ||
    t('message.integer-value-out-of-range', { min, max: MAX_INTEGER })
  );
};

interface FieldTypeInput {
  field: RegistryField;
  label: string;
  choices: RegistryOption[];
  disabled: boolean;
  placeholder?: string;
  references: ReturnType<typeof useRegistryReferences>;
  onChoiceChange?: (key: string) => void;
}

/** The form-field type, rules and props for fields drawn by `getField`. */
export const fieldTypeConfig = ({
  field,
  label,
  choices,
  disabled,
  placeholder,
  references,
  onChoiceChange,
}: FieldTypeInput): Partial<FieldProp> => {
  const base = { isDisabled: disabled };
  switch (field.kind) {
    case 'reference':
    case 'references':
      return {
        type: FieldTypes.AUTOCOMPLETE,
        placeholder: references.needsDomain
          ? t('message.select-domain-to-add-data-product')
          : placeholder ??
            t('label.search-entity', { entity: inlineTypeName(label) }),
        rules: {
          validate: (value) => {
            const broken = references.brokenRule(value);

            return broken ? t(broken) : true;
          },
        },
        props: {
          ...base,
          options: references.options,
          multiple: field.kind === 'references',
          isLoading: references.loading,
          filterOption: () => true,
          onFocus: () => references.setQuery((current) => current ?? ''),
          onSearchChange: references.setQuery,
        },
      };
    case 'lines':
      return {
        type: FieldTypes.AUTOCOMPLETE,
        placeholder: t('message.type-and-press-enter'),
        props: {
          ...base,
          multiple: true,
          allowsCreation: true,
          hideDropdown: true,
          options: [],
        },
      };
    case 'choice':
      return {
        type: FieldTypes.SELECT,
        placeholder: t('label.select'),
        props: {
          ...base,
          options: choices,
          onSelectionChange:
            onChoiceChange && ((key) => onChoiceChange(String(key))),
        },
      };
    case 'integer':
      return {
        type: FieldTypes.NUMBER,
        rules: { validate: validateInteger(field) },
      };
    default:
      return {};
  }
};

/** Rejects an empty, or only blank, value when the field is required. */
export const requiredRule = (field: RegistryField, message: string) => ({
  required: field.required ? message : undefined,
  validate: (value: unknown) =>
    !field.required ||
    typeof value !== 'string' ||
    Boolean(value.trim()) ||
    message,
});
