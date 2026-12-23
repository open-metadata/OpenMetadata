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
import { compare } from 'fast-json-patch';
import { t } from 'i18next';
import { cloneDeep, get, isEqual, kebabCase, maxBy, set, unset } from 'lodash';
import type { DataAssetRuleValidation } from '../../../context/RuleEnforcementProvider/RuleEnforcementProvider.interface';
import { EntityType } from '../../../enums/entity.enum';
import {
  AIComplianceRecord,
  ApplicationType,
  ComplianceFramework,
  ComplianceRecordStatus,
} from '../../../generated/api/ai/createAIApplication';
import { Operation } from '../../../generated/entity/policies/policy';
import type { EntityReference } from '../../../generated/type/entityReference';
import type {
  RegistryAsset,
  RegistryAssetType,
} from '../../../rest/aiRegistryAPI';
import { getDomainFqnsWithAncestors } from '../../../utils/DomainFilterUtils';
import type { DerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import {
  CONFIGURATION_TITLES,
  EU_ASSESSMENT_PATH,
  IDENTITY_FIELDS,
  REGISTRY_CONFIGURATION,
} from './RegistryAssetForm.constants';
import type {
  RegistryField,
  RegistryOption,
  RegistryValues,
} from './RegistryAssetForm.types';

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

const choice = (value: string) => ({ id: value, label: value });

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
      return items.map(choice);
    case 'references':
      return items.map(referenceOption);
    case 'files':
    case 'tools':
      return items;
    case 'lines':
      return items.join('\n');
    default:
      return value ?? '';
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
  return Object.fromEntries(
    allFields(type).map((field) => [
      registryFieldName(field),
      field.defaultChoice && !get(asset, field.path)
        ? choice(field.defaultChoice)
        : fieldDefault(field, asset),
    ])
  );
}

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

export const getRegistrySteps = (
  type: RegistryAssetType,
  isAgent: boolean,
  metadataOnly = false
) => {
  const identity = IDENTITY_FIELDS;
  const configuration = REGISTRY_CONFIGURATION[type];
  const steps = [{ label: 'identify', fields: identity }];
  const review = { label: 'review', fields: [] };
  if (metadataOnly) {
    return [...steps, review];
  }
  if (type === 'aiApplication') {
    const remaining = configuration.filter(
      (field) => field.path !== 'applicationType'
    );
    const applicationType = configuration.find(
      (field) => field.path === 'applicationType'
    );
    if (applicationType) {
      steps[0].fields = [identity[0], applicationType, ...identity.slice(1)];
    }
    const risk = remaining.filter(
      (field) =>
        field.path.startsWith('euAIAct.') ||
        field.path.includes('.riskAssessment.')
    );
    const deployment = remaining.filter(
      (field) =>
        field.path.startsWith('scopeAndDeployment.') ||
        field.path.includes('.dataClassification.') ||
        [
          'dataSources',
          'developmentStage',
          'deploymentUrl',
          'sourceCode',
        ].includes(field.path)
    );
    const links = remaining.filter(
      (field) => !risk.includes(field) && !deployment.includes(field)
    );
    if (isAgent) {
      steps.push({ label: 'configuration', fields: links });
    }
    steps.push(
      {
        label: 'data-and-deployment',
        fields: isAgent ? deployment : [...links, ...deployment],
      },
      { label: 'risk-classification', fields: risk }
    );
  } else {
    steps.push({ label: CONFIGURATION_TITLES[type], fields: configuration });
  }

  return [...steps, review];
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
