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

import { TFunction } from 'i18next';
import { isEmpty, isUndefined, uniqBy } from 'lodash';
import {
  ALERT_AI_DEFAULT_DOWNSTREAM_DEPTH,
  EXTERNAL_CATEGORY_OPTIONS,
} from '../../../constants/Alerts.constants';
import {
  ArgumentsInput,
  Effect,
  EventFilterRule,
  InputType,
  SubscriptionCategory,
  SubscriptionType,
} from '../../../generated/events/eventSubscription';
import {
  AlertAiFormChangeHandler,
  AlertAiFormValue,
  ModifiedCreateEventSubscription,
  ModifiedDestination,
  ModifiedEventSubscription,
  RuleSectionField,
} from '../../../utils/AlertsClassBase.interface';
import { getConfigFieldFromDestinationType } from '../../../utils/ObservabilityUtils';

export type WebhookDestinationType =
  | SubscriptionType.Slack
  | SubscriptionType.MSTeams
  | SubscriptionType.GChat
  | SubscriptionType.Webhook;

/** Returns true when a destination type belongs to the internal subscription categories. */
export const isInternalDestination = (destinationType?: string) =>
  Boolean(destinationType) &&
  Object.values(SubscriptionCategory).includes(
    destinationType as SubscriptionCategory
  ) &&
  destinationType !== SubscriptionCategory.External;

/** Narrows destination types that require webhook-style configuration fields. */
export const isWebhookDestination = (
  destinationType?: string
): destinationType is WebhookDestinationType =>
  destinationType === SubscriptionType.Slack ||
  destinationType === SubscriptionType.MSTeams ||
  destinationType === SubscriptionType.GChat ||
  destinationType === SubscriptionType.Webhook;

/** Normalizes API string/string-array values into arrays for multi-value inputs. */
export const getStringArrayValue = (value?: string | string[]) => {
  if (Array.isArray(value)) {
    return value;
  }

  return value ? [value] : [];
};

/** Splits comma-separated text input into the string-array payload expected by alert rules. */
export const getCommaSeparatedStringArray = (value: string) =>
  value
    .split(',')
    .map((item) => item.trim())
    .filter(Boolean);

/** Builds a path to an alert rule argument field inside the nested form value. */
export const getArgumentPath = (
  field: 'actions' | 'filters',
  name: number,
  index: number,
  key: 'input' | 'name'
) => ['input', field, name, 'arguments', index, key];

/** Builds a stable validation-error key for nested alert form fields. */
export const getValidationPath = (...path: (string | number)[]) =>
  path.join('.');

/** Converts string-array rule values into display text for Core UI inputs. */
export const getCommaSeparatedValues = (value?: string | string[]) =>
  Array.isArray(value) ? value.join(', ') : value ?? '';

/** Normalizes scalar or array values for Core UI multi-select selected item state. */
export const getListValue = (value?: string | string[]) =>
  getStringArrayValue(value);

/** Reads the selected alert source from create/edit form values or existing alert details. */
export const getAlertAiResources = (
  value: AlertAiFormValue,
  alert?: ModifiedEventSubscription
) => {
  if ('resources' in value && value.resources) {
    return value.resources;
  }

  if (alert?.filteringRules?.resources) {
    return alert.filteringRules.resources;
  }

  return 'filteringRules' in value ? value.filteringRules?.resources ?? [] : [];
};

/**
 * Whether a rule section displays. Once the server has said whether the sources support any rule
 * of its kind, it displays when they do. Until then, a view keeps the parent's flag, and a form
 * displays it only for rules the alert already holds, so a saved alert never hides them.
 */
const resolveSectionDisplay = (
  isViewOnly: boolean | undefined,
  hasSources: boolean,
  hasRules: boolean | undefined,
  chosenRules: ArgumentsInput[],
  shouldShowSection: boolean
): boolean => {
  if (!hasSources) {
    return shouldShowSection;
  }
  if (!isUndefined(hasRules)) {
    return hasRules;
  }

  return isViewOnly ? shouldShowSection : !isEmpty(chosenRules);
};

/** Derives the selected rules and section-visibility inputs for the AI alert form fields. */
export const getAlertAiSectionInputs = ({
  value,
  isViewOnly,
  selectedSources,
  hasFilters,
  hasTriggers,
  shouldShowActionsSection,
  shouldShowFiltersSection,
}: {
  value: AlertAiFormValue;
  isViewOnly?: boolean;
  selectedSources: string[];
  hasFilters?: boolean;
  hasTriggers?: boolean;
  shouldShowActionsSection: boolean;
  shouldShowFiltersSection: boolean;
}) => {
  const hasSources = !isEmpty(selectedSources);
  const selectedFilters = value.input?.filters ?? [];
  const selectedTriggers = value.input?.actions ?? [];

  return {
    selectedFilters,
    selectedTriggers,
    shouldDisplayFiltersSection: resolveSectionDisplay(
      isViewOnly,
      hasSources,
      hasFilters,
      selectedFilters,
      shouldShowFiltersSection
    ),
    shouldDisplayActionsSection: resolveSectionDisplay(
      isViewOnly,
      hasSources,
      hasTriggers,
      selectedTriggers,
      shouldShowActionsSection
    ),
  };
};

/** Computes which configuration sections should render in edit and read-only modes. */
export const getAlertAiSectionVisibility = ({
  isViewOnly,
  selectedFilters,
  selectedSources,
  selectedTriggers,
  shouldShowActionsSection,
  shouldShowFiltersSection,
}: {
  isViewOnly?: boolean;
  selectedFilters: ArgumentsInput[];
  selectedSources: string[];
  selectedTriggers: ArgumentsInput[];
  shouldShowActionsSection: boolean;
  shouldShowFiltersSection: boolean;
}) => ({
  shouldRenderActionsSection:
    shouldShowActionsSection && (!isViewOnly || !isEmpty(selectedTriggers)),
  shouldRenderFiltersSection:
    shouldShowFiltersSection && (!isViewOnly || !isEmpty(selectedFilters)),
  shouldRenderSourceSection: !isViewOnly || !isEmpty(selectedSources),
});

/**
 * A saved alert that is switched off keeps its fields read-only until it is switched back on; the
 * switch itself and Save/Cancel stay active. A new alert stays editable when switched off, so it
 * can still be filled in and saved disabled. A view-only form is read-only whatever the state.
 */
export const getAlertFieldAccess = ({
  alert,
  isEditMode = false,
  isViewOnly,
  value,
}: {
  alert?: ModifiedEventSubscription;
  isEditMode?: boolean;
  isViewOnly?: boolean;
  value: AlertAiFormValue;
}) => {
  const isAlertEnabled = value.enabled !== false;
  const isFieldDisabled =
    Boolean(isViewOnly) || (isEditMode && !isAlertEnabled);

  return {
    isAlertEnabled,
    isFieldDisabled,
    areRulesReadOnly: isFieldDisabled || alert?.hasRulesWithoutSelections,
  };
};

/**
 * Returns a copy of `source` with `path` set to `nextValue`, cloning only the nodes along the path
 * and sharing every off-path branch by reference — a cheaper immutable update than deep-cloning the
 * whole form value on each keystroke. (It does not reduce re-renders: the destination rows are
 * index-keyed and unmemoized. The functional `updateAlertAiValue` below is the real write fix.)
 * Missing containers are created as array or object based on the next path segment.
 */
export const setValueAtPath = (
  source: AlertAiFormValue,
  path: (string | number)[],
  nextValue: unknown
): AlertAiFormValue => {
  if (path.length === 0) {
    return nextValue as AlertAiFormValue;
  }

  const [head, ...rest] = path;
  const src = source as unknown;
  const container = (Array.isArray(src)
    ? [...src]
    : { ...(src as Record<string, unknown>) }) as unknown as Record<
    string | number,
    unknown
  >;

  const currentChild = container[head];
  const emptyContainer = typeof rest[0] === 'number' ? [] : {};
  const child =
    currentChild === undefined || currentChild === null
      ? emptyContainer
      : currentChild;

  container[head] =
    rest.length === 0
      ? nextValue
      : setValueAtPath(child as AlertAiFormValue, rest, nextValue);

  return container as unknown as AlertAiFormValue;
};

/**
 * Applies an immutable nested update via a functional updater so rapid successive writes compose
 * against the LATEST state instead of a captured render-time snapshot — without this two quick
 * fills (header key then value) clobber each other and emit an empty header key the backend rejects.
 * `_value` is retained for call-site compatibility and intentionally unused.
 */
export const updateAlertAiValue = (
  _value: AlertAiFormValue,
  onChange: AlertAiFormChangeHandler | undefined,
  path: (string | number)[],
  nextValue: unknown
) => {
  onChange?.(
    (prev) =>
      setValueAtPath(prev, path, nextValue) as ModifiedCreateEventSubscription
  );
};

/** Provides label and placeholder copy for text-based alert rule arguments. */
export const getTextArgumentCopy = (argument: string, t: TFunction) => {
  switch (argument) {
    case 'dataProductIdList':
      return {
        label: t('label.data-product'),
        placeholder: t('label.search-by-type', {
          type: t('label.data-product-lowercase'),
        }),
      };
    case 'domainList':
      return {
        label: t('label.domain'),
        placeholder: t('label.search-by-type', {
          type: t('label.domain-lowercase'),
        }),
      };
    case 'fqnList':
      return {
        label: t('label.fqn-uppercase'),
        placeholder: t('label.search-by-type', {
          type: t('label.fqn-uppercase'),
        }),
      };
    case 'tableNameList':
      return {
        label: t('label.table'),
        placeholder: t('label.search-by-type', {
          type: t('label.table-lowercase'),
        }),
      };
    case 'ownerNameList':
      return {
        label: t('label.owner'),
        placeholder: t('label.search-by-type', {
          type: t('label.owner-lowercase-plural'),
        }),
      };
    case 'updateByUserList':
    case 'userList':
      return {
        label: t('label.user'),
        placeholder: t('label.search-by-type', {
          type: t('label.user'),
        }),
      };
    case 'entityIdList':
      return {
        label: t('label.entity-id', { entity: t('label.data-asset') }),
        placeholder: t('label.search-by-type', {
          type: t('label.entity-id', { entity: t('label.data-asset') }),
        }),
      };
    case 'testSuiteList':
      return {
        label: t('label.test-suite'),
        placeholder: t('label.search-by-type', {
          type: t('label.test-suite'),
        }),
      };
    default:
      return {
        label: t('label.entity'),
        placeholder: t('label.search-by-type', {
          type: t('label.entity-lowercase'),
        }),
      };
  }
};

/** Computes add-rule affordance flags for a filter or trigger rule section. */
// Each rule on offer can be chosen once, as in the classic form. A trigger applies to the sources
// it names, so an alert on several sources needs one trigger for each of them.
export const getRuleSectionFlags = ({
  isViewOnly,
  selectedRules,
  selectedSources,
  supportedRules,
}: {
  isViewOnly?: boolean;
  selectedRules: ArgumentsInput[];
  selectedSources?: string[];
  supportedRules?: EventFilterRule[];
}) => ({
  canAddRule: selectedRules.length < (supportedRules?.length ?? 0),
  isAddDisabled: isEmpty(selectedSources),
  showAddButton: !isViewOnly,
});

/**
 * Builds rule dropdown items and disables rules that are already selected. A saved rule the sources
 * no longer offer, or that the server has not described yet, is still listed by its name, disabled,
 * so the dropdown never shows it blank.
 */
export const getRuleItems = (
  supportedRules: EventFilterRule[] | undefined,
  selectedRules: ArgumentsInput[]
) => {
  const offered = (supportedRules ?? [])
    .filter((rule): rule is EventFilterRule & { name: string } =>
      Boolean(rule.name)
    )
    .map((rule) => ({
      id: rule.name,
      isDisabled: selectedRules.some(
        (selectedRule) => selectedRule.name === rule.name
      ),
      label: rule.displayName ?? rule.name,
    }));
  const unknown = uniqBy(
    selectedRules.filter(
      (rule): rule is ArgumentsInput & { name: string } =>
        Boolean(rule.name) && !offered.some((item) => item.id === rule.name)
    ),
    'name'
  ).map((rule) => ({ id: rule.name, isDisabled: true, label: rule.name }));

  return [...offered, ...unknown];
};

/** Returns translated copy used by filter and trigger rule sections. */
export const getRuleCopy = (field: RuleSectionField, t: TFunction) => {
  const label = field === 'filters' ? t('label.filter') : t('label.trigger');

  return {
    description:
      field === 'filters'
        ? t('message.alerts-filter-description')
        : t('message.alerts-trigger-description'),
    label,
    placeholder: t('label.select-field', { field: label }),
  };
};

/** Resolves argument names to render for a selected rule, using descriptors when runtime input is required. */
export const getRuntimeArguments = (
  selectedRule: ArgumentsInput | undefined,
  supportedRules: EventFilterRule[] | undefined
) => {
  const selectedRuleConfig = supportedRules?.find(
    (rule) => rule.name === selectedRule?.name
  );

  return selectedRuleConfig?.inputType === InputType.Runtime
    ? selectedRuleConfig.arguments ?? []
    : selectedRule?.arguments
        ?.map((argument) => argument.name)
        .filter((argument): argument is string => Boolean(argument)) ?? [];
};

/** Returns selected rules with one rule name changed and its argument skeleton reset. */
export const getRulesWithName = ({
  index,
  ruleName,
  selectedRules,
  supportedRules,
}: {
  index: number;
  ruleName: string;
  selectedRules: ArgumentsInput[];
  supportedRules?: EventFilterRule[];
}) => {
  const nextRules = [...selectedRules];
  nextRules[index] = {
    ...nextRules[index],
    arguments: supportedRules
      ?.find((rule) => rule.name === ruleName)
      ?.arguments?.map((argument) => ({ input: [], name: argument })),
    name: ruleName,
  };

  return nextRules;
};

/** Returns selected rules with one include/exclude effect changed. */
export const getRulesWithEffect = (
  selectedRules: ArgumentsInput[],
  index: number,
  isIncluded: boolean
) => {
  const nextRules = [...selectedRules];
  nextRules[index] = {
    ...nextRules[index],
    effect: isIncluded ? Effect.Include : Effect.Exclude,
  };

  return nextRules;
};

/** Appends a new include rule placeholder. */
export const getRulesWithAddedRule = (selectedRules: ArgumentsInput[]) => [
  ...selectedRules,
  { effect: Effect.Include },
];

/** Removes a rule by index from the selected rules array. */
export const getRulesWithoutIndex = (
  selectedRules: ArgumentsInput[],
  index: number
) => selectedRules.filter((_, ruleIndex) => ruleIndex !== index);

/** Checks whether there is at least one configured external destination to test. */
export const hasExternalDestinationConfig = (
  destinations: ModifiedDestination[]
) =>
  destinations.some(
    (destination) =>
      destination.category === SubscriptionCategory.External &&
      EXTERNAL_CATEGORY_OPTIONS.some((item) => item.value === destination.type)
  );

/** Creates the destination payload update when the destination category dropdown changes. */
export const getDestinationTypeUpdate = (
  destination: ModifiedDestination,
  nextDestinationType: string
): ModifiedDestination => {
  if (nextDestinationType.startsWith('header-')) {
    return destination;
  }

  const isInternalDestinationType = isInternalDestination(nextDestinationType);
  const destinationType = nextDestinationType as
    | SubscriptionCategory
    | SubscriptionType;
  const configField = getConfigFieldFromDestinationType(nextDestinationType);
  const nextDestination: Omit<ModifiedDestination, 'type'> & {
    type?: SubscriptionType;
  } = {
    category: isInternalDestinationType
      ? (nextDestinationType as SubscriptionCategory)
      : SubscriptionCategory.External,
    destinationType,
    config: configField ? { [configField]: true } : undefined,
    downstreamDepth: undefined,
    notifyDownstream: undefined,
  };

  nextDestination.type = isInternalDestinationType
    ? undefined
    : (nextDestinationType as SubscriptionType);

  return nextDestination as ModifiedDestination;
};

/** Toggles notify-downstream while keeping downstream depth consistent with OSS defaults. */
export const getDestinationWithNotifyDownstream = (
  destination: ModifiedDestination,
  notifyDownstream: boolean
): ModifiedDestination => ({
  ...destination,
  downstreamDepth: notifyDownstream
    ? destination?.downstreamDepth ?? ALERT_AI_DEFAULT_DOWNSTREAM_DEPTH
    : undefined,
  notifyDownstream,
});
