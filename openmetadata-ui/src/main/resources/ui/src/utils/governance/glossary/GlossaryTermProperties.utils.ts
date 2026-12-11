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

import { compare, Operation } from 'fast-json-patch';
import { isEmpty, isEqual, omit, pickBy } from 'lodash';
import {
  CreateGlossaryTerm,
  GlossaryTermProperty,
} from '../../../generated/api/data/createGlossaryTerm';
import { GlossaryTermPropertyImpact } from '../../../generated/api/data/glossaryTermPropertyImpact';
import { EffectiveGlossaryTermProperty } from '../../../generated/entity/data/glossaryTerm';
import { EntityReference } from '../../../generated/entity/type';
import { GlossaryTermPropertyDatatype } from '../../../generated/type/glossaryTermProperty';
import {
  MULTI_VALUED_DATATYPES,
  PROPERTY_MAX_MARKDOWN_LENGTH,
  PROPERTY_MAX_MULTI_VALUES,
  PROPERTY_MAX_NAME_LENGTH,
  PROPERTY_MAX_VALUE_LENGTH,
  PROPERTY_MIN_ENUM_VALUES,
} from './GlossaryTermProperties.constants';
import {
  GlossaryTermPropertyCounts,
  GlossaryTermPropertyDraft,
  GlossaryTermPropertyDraftErrors,
  GlossaryTermPropertyError,
  GlossaryTermPropertyImpactItem,
  GlossaryTermPropertyMode,
  GlossaryTermPropertyRow,
  GlossaryTermPropertySource,
  GlossaryTermWithProperties,
  InheritedPropertyEntry,
} from './GlossaryTermProperties.types';

// Characters basic.json#/customPropertyName rejects. Anything else it allows stays.
const DISALLOWED_NAME_CHARS = /[^A-Za-z0-9 _\-.,;%#@!'(){}[\]|=+?`]/g;
const INTEGER_PATTERN = /^[+-]?\d+$/;
const DECIMAL_PATTERN = /^[+-]?(\d+(\.\d*)?|\.\d+)$/;
const DATE_PATTERN = /^\d{4}-\d{2}-\d{2}$/;
const DATE_TIME_PATTERN =
  /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(:\d{2}(\.\d+)?)?(Z|[+-]\d{2}:\d{2})?$/;

export const EMPTY_PROPERTY_DRAFT: GlossaryTermPropertyDraft = {
  displayName: '',
  datatype: GlossaryTermPropertyDatatype.String,
  enumValuesText: '',
  entityTypes: [],
  value: '',
  description: '',
  required: false,
  inheritable: true,
  multiValued: false,
};

/** Derives the stored name from the label: drops what the name pattern rejects and any leading symbol. */
export const sanitizePropertyName = (displayName: string): string =>
  displayName
    .replace(DISALLOWED_NAME_CHARS, '')
    .replace(/\s+/g, ' ')
    .trim()
    .replace(/^[^A-Za-z0-9]+/, '')
    .slice(0, PROPERTY_MAX_NAME_LENGTH)
    .trim();

export const parseEnumValues = (text: string): string[] => [
  ...new Set(
    text
      .split(',')
      .map((value) => value.trim())
      .filter((value) => value !== '')
  ),
];

const isValidDate = (value: string): boolean => {
  if (!DATE_PATTERN.test(value)) {
    return false;
  }
  const parsed = new Date(`${value}T00:00:00Z`);

  return (
    !Number.isNaN(parsed.getTime()) && parsed.toISOString().startsWith(value)
  );
};

export const isHttpUrl = (value: string): boolean => {
  try {
    const { protocol } = new URL(value);

    return protocol === 'http:' || protocol === 'https:';
  } catch {
    return false;
  }
};

const VALUE_ERROR_KEYS: Partial<Record<GlossaryTermPropertyDatatype, string>> =
  {
    [GlossaryTermPropertyDatatype.Integer]:
      'message.glossary-term-property-invalid-integer',
    [GlossaryTermPropertyDatatype.Decimal]:
      'message.glossary-term-property-invalid-number',
    [GlossaryTermPropertyDatatype.Boolean]:
      'message.glossary-term-property-invalid-boolean',
    [GlossaryTermPropertyDatatype.Date]:
      'message.glossary-term-property-invalid-date',
    [GlossaryTermPropertyDatatype.DateTime]:
      'message.glossary-term-property-invalid-date-time',
    [GlossaryTermPropertyDatatype.Enum]:
      'message.glossary-term-property-invalid-enum',
    [GlossaryTermPropertyDatatype.URL]: 'message.url-must-use-http-or-https',
  };

const isLexicallyValid = (
  property: Pick<GlossaryTermProperty, 'datatype' | 'enumValues'>,
  value: string
): boolean => {
  switch (property.datatype) {
    case GlossaryTermPropertyDatatype.Integer:
      return INTEGER_PATTERN.test(value);
    case GlossaryTermPropertyDatatype.Decimal:
      return DECIMAL_PATTERN.test(value);
    case GlossaryTermPropertyDatatype.Boolean:
      return value === 'true' || value === 'false';
    case GlossaryTermPropertyDatatype.Date:
      return isValidDate(value);
    case GlossaryTermPropertyDatatype.DateTime:
      return DATE_TIME_PATTERN.test(value) && !Number.isNaN(Date.parse(value));
    case GlossaryTermPropertyDatatype.Enum:
      return Boolean(property.enumValues?.includes(value));
    case GlossaryTermPropertyDatatype.URL:
      return isHttpUrl(value);
    default:
      return true;
  }
};

/** Checks one value the way the server checks its lexical form; undefined means valid. */
export const validatePropertyValue = (
  property: Pick<GlossaryTermProperty, 'datatype' | 'enumValues'>,
  value: string
): GlossaryTermPropertyError | undefined => {
  if (value === '') {
    return undefined;
  }
  const maxLength =
    property.datatype === GlossaryTermPropertyDatatype.Markdown
      ? PROPERTY_MAX_MARKDOWN_LENGTH
      : PROPERTY_MAX_VALUE_LENGTH;
  if (value.length > maxLength) {
    return {
      key: 'message.glossary-term-property-value-too-long',
      values: { max: maxLength },
    };
  }
  const key = VALUE_ERROR_KEYS[property.datatype];

  return key && !isLexicallyValid(property, value) ? { key } : undefined;
};

/** Splits typed text into the stored list: one value, or a comma list for a multi-valued property. */
export const toPropertyValues = (
  property: Pick<GlossaryTermProperty, 'multiValued'>,
  text: string
): string[] => {
  if (text.trim() === '') {
    return [];
  }

  return property.multiValued ? parseEnumValues(text) : [text];
};

export const fromPropertyValues = (
  property: Pick<GlossaryTermProperty, 'multiValued'>,
  values: string[] = []
): string => (property.multiValued ? values.join(', ') : values[0] ?? '');

const validateValues = (
  property: Pick<
    GlossaryTermProperty,
    'datatype' | 'enumValues' | 'multiValued'
  >,
  text: string
): GlossaryTermPropertyError | undefined => {
  const values = toPropertyValues(property, text);
  if (values.length > PROPERTY_MAX_MULTI_VALUES) {
    return {
      key: 'message.glossary-term-property-too-many-values',
      values: { max: PROPERTY_MAX_MULTI_VALUES },
    };
  }

  return values
    .map((value) => validatePropertyValue(property, value))
    .find(Boolean);
};

interface ValidateDraftParams {
  draft: GlossaryTermPropertyDraft;
  mode: GlossaryTermPropertyMode;
  /** Names taken by the term's own and inherited properties, compared ignoring case. */
  takenNames: string[];
  /** The definition being edited; its datatype and enum win over the draft. */
  existing?: GlossaryTermProperty;
  /** True when the draft's own value must be filled, as for a required property on a term. */
  requiresValue?: boolean;
}

const validateDraftName = (
  draft: GlossaryTermPropertyDraft,
  mode: GlossaryTermPropertyMode,
  takenNames: string[]
): GlossaryTermPropertyError | undefined => {
  if (mode === 'value') {
    return undefined;
  }
  const name = sanitizePropertyName(draft.displayName);
  if (isEmpty(name)) {
    return { key: 'message.glossary-term-property-name-required' };
  }
  const isTaken = takenNames.some(
    (taken) => taken.toLowerCase() === name.toLowerCase()
  );

  return mode === 'new' && isTaken
    ? { key: 'message.glossary-term-property-name-exists' }
    : undefined;
};

const validateDraftEnum = (
  datatype: GlossaryTermPropertyDatatype,
  enumValues: string[] | undefined,
  mode: GlossaryTermPropertyMode
): GlossaryTermPropertyError | undefined => {
  if (mode === 'value' || datatype !== GlossaryTermPropertyDatatype.Enum) {
    return undefined;
  }

  return (enumValues?.length ?? 0) < PROPERTY_MIN_ENUM_VALUES
    ? {
        key: 'message.glossary-term-property-enum-minimum',
        values: { min: PROPERTY_MIN_ENUM_VALUES },
      }
    : undefined;
};

const validateDraftEntityTypes = (
  datatype: GlossaryTermPropertyDatatype,
  entityTypes: string[],
  mode: GlossaryTermPropertyMode
): GlossaryTermPropertyError | undefined =>
  mode !== 'value' &&
  datatype === GlossaryTermPropertyDatatype.EntityReference &&
  entityTypes.length === 0
    ? { key: 'message.glossary-term-property-entity-types-required' }
    : undefined;

export const validatePropertyDraft = ({
  draft,
  mode,
  takenNames,
  existing,
  requiresValue = false,
}: ValidateDraftParams): GlossaryTermPropertyDraftErrors => {
  const datatype = existing?.datatype ?? draft.datatype;
  const enumValues =
    mode === 'value' && existing
      ? existing.enumValues
      : parseEnumValues(draft.enumValuesText);

  const nameError = validateDraftName(draft, mode, takenNames);
  const enumError = validateDraftEnum(datatype, enumValues, mode);
  const entityTypesError = validateDraftEntityTypes(
    datatype,
    draft.entityTypes,
    mode
  );
  const valueError =
    requiresValue && draft.value.trim() === ''
      ? { key: 'message.glossary-term-property-value-required' }
      : validateValues(
          {
            datatype,
            enumValues,
            multiValued: existing?.multiValued ?? draft.multiValued,
          },
          draft.value
        );

  return pickBy({
    displayName: nameError,
    enumValues: enumError,
    entityTypes: entityTypesError,
    value: valueError,
  });
};

/** Builds the definition the server stores; `inheritable` is left to the server default. */
export const buildPropertyDefinition = (
  draft: GlossaryTermPropertyDraft,
  isGlossaryDefinition = false
): GlossaryTermProperty => {
  const displayName = draft.displayName.trim();
  const description = draft.description.trim();
  const { datatype } = draft;

  return {
    name: sanitizePropertyName(draft.displayName),
    ...(displayName ? { displayName } : {}),
    datatype,
    ...(datatype === GlossaryTermPropertyDatatype.Enum
      ? { enumValues: parseEnumValues(draft.enumValuesText) }
      : {}),
    ...(datatype === GlossaryTermPropertyDatatype.EntityReference
      ? { entityTypes: draft.entityTypes }
      : {}),
    ...(draft.multiValued && MULTI_VALUED_DATATYPES.includes(datatype)
      ? { multiValued: true }
      : {}),
    ...(description ? { description } : {}),
    ...(draft.required ? { required: true } : {}),
    // Absent means on, so only the off state is stored; a glossary definition may not carry it.
    ...(!isGlossaryDefinition && !draft.inheritable
      ? { inheritable: false }
      : {}),
  };
};

export const getPropertyLabel = (property: GlossaryTermProperty): string =>
  property.displayName || property.name;

export const getPropertySource = (
  entry: EffectiveGlossaryTermProperty
): GlossaryTermPropertySource => {
  if (!entry.inherited) {
    return { kind: 'declared' };
  }
  if (entry.declaredBy.type === 'glossary') {
    return { kind: 'glossary' };
  }

  return {
    kind: 'ancestor',
    from: entry.declaredBy.displayName || entry.declaredBy.name || '',
  };
};

export const isMissingRequiredValue = (
  entry: Pick<EffectiveGlossaryTermProperty, 'property' | 'values'>
): boolean => Boolean(entry.property.required) && entry.values.length === 0;

interface TermWithEffectiveProperties {
  effectiveProperties?: EffectiveGlossaryTermProperty[];
  children?: TermWithEffectiveProperties[];
}

export const hasEffectiveProperties = (
  terms: TermWithEffectiveProperties[]
): boolean =>
  terms.some(
    (term) =>
      !isEmpty(term.effectiveProperties) ||
      hasEffectiveProperties(term.children ?? [])
  );

export const getPropertyCounts = (
  effectiveProperties: EffectiveGlossaryTermProperty[] = []
): GlossaryTermPropertyCounts => {
  const counts = { own: 0, fromTerms: 0, fromGlossary: 0, set: 0, missing: 0 };
  effectiveProperties.forEach((entry) => {
    const { kind } = getPropertySource(entry);
    if (kind === 'declared') {
      counts.own++;
    } else if (kind === 'glossary') {
      counts.fromGlossary++;
    } else {
      counts.fromTerms++;
    }
    if (entry.values.length > 0) {
      counts.set++;
    }
    if (isMissingRequiredValue(entry)) {
      counts.missing++;
    }
  });

  return counts;
};

const SOURCE_ORDER: Record<GlossaryTermPropertySource['kind'], number> = {
  glossary: 0,
  ancestor: 1,
  declared: 2,
};

export const sortEffectiveProperties = (
  effectiveProperties: EffectiveGlossaryTermProperty[] = []
): EffectiveGlossaryTermProperty[] =>
  [...effectiveProperties].sort(
    (a, b) =>
      SOURCE_ORDER[getPropertySource(a).kind] -
      SOURCE_ORDER[getPropertySource(b).kind]
  );

/** The definitions a term created under `effectiveProperties`' owner gets, with no values. */
export const getInheritableEntries = (
  effectiveProperties: EffectiveGlossaryTermProperty[] = []
): InheritedPropertyEntry[] =>
  effectiveProperties
    .filter((entry) => entry.property.inheritable !== false)
    .map(({ property, declaredBy }) => ({ property, declaredBy }));

/** A glossary's definitions in the shape of a term's rows; a glossary stores no values. */
export const getDefinitionEntries = (
  glossary: EntityReference,
  propertyDefinitions: GlossaryTermProperty[] = []
): EffectiveGlossaryTermProperty[] =>
  propertyDefinitions.map((property) => ({
    property,
    declaredBy: glossary,
    inherited: false,
    values: [],
  }));

/** A top-level term gets exactly the glossary's definitions. */
export const getGlossaryEntries = (
  glossary: EntityReference,
  propertyDefinitions: GlossaryTermProperty[] = []
): InheritedPropertyEntry[] =>
  propertyDefinitions.map((property) => ({ property, declaredBy: glossary }));

const getBooleanLabelKey = (value: string): string =>
  value === 'true' ? 'label.true-value' : 'label.false-value';

export const formatPropertyValue = (
  property: Pick<GlossaryTermProperty, 'datatype' | 'unit'>,
  values: string[],
  translate: (key: string) => string
): string | undefined => {
  if (values.length === 0) {
    return undefined;
  }
  const isBoolean = property.datatype === GlossaryTermPropertyDatatype.Boolean;
  const text = values
    .map((value) => (isBoolean ? translate(getBooleanLabelKey(value)) : value))
    .join(', ');

  return property.unit ? `${text} ${property.unit}` : text;
};

/** Names the owner already has: a term counts the definitions it gets from above, a glossary its own. */
export const getTermPropertyNames = (
  owner: Pick<
    GlossaryTermWithProperties,
    'effectiveProperties' | 'propertyDefinitions'
  >
): string[] =>
  owner.effectiveProperties
    ? owner.effectiveProperties.map((entry) => entry.property.name)
    : (owner.propertyDefinitions ?? []).map((definition) => definition.name);

const valuePath = (name: string) => `/propertyValues/${name}`;

/**
 * A value operation: `undefined` resets the key, a list (possibly empty) sets it. A value is
 * always written under its own key, even when this copy has no values: the server creates the
 * map, and a whole-map write would drop values another editor saved since this copy was read.
 */
const buildValueOperations = (
  term: Pick<GlossaryTermWithProperties, 'propertyValues'>,
  name: string,
  values: string[] | undefined
): Operation[] => {
  if (values === undefined) {
    return term.propertyValues && name in term.propertyValues
      ? [{ op: 'remove', path: valuePath(name) }]
      : [];
  }

  return [{ op: 'add', path: valuePath(name), value: values }];
};

const definitionIndex = (
  term: Pick<GlossaryTermWithProperties, 'propertyDefinitions'>,
  name: string
): number =>
  (term.propertyDefinitions ?? []).findIndex(
    (definition) => definition.name === name
  );

/** Guards an index-addressed edit: the server rejects the patch when the list moved. */
const guardDefinition = (
  term: Pick<GlossaryTermWithProperties, 'propertyDefinitions'>,
  index: number
): Operation => ({
  op: 'test',
  path: `/propertyDefinitions/${index}/name`,
  value: term.propertyDefinitions?.[index]?.name,
});

/** Appends the definition, which the server does for a copy that has none too, as for values. */
export const buildAddPropertyPatch = (
  term: Pick<
    GlossaryTermWithProperties,
    'propertyDefinitions' | 'propertyValues'
  >,
  definition: GlossaryTermProperty,
  values: string[]
): Operation[] => [
  { op: 'add', path: '/propertyDefinitions/-', value: definition },
  ...(values.length > 0
    ? buildValueOperations(term, definition.name, values)
    : []),
];

/** Edits the label, description and allowed values; the name and datatype never change. */
export const buildEditPropertyPatch = (
  term: Pick<
    GlossaryTermWithProperties,
    'propertyDefinitions' | 'propertyValues'
  >,
  name: string,
  updated: GlossaryTermProperty,
  /** Undefined leaves the term's stored values alone, for a caller who may not edit them. */
  values?: string[]
): Operation[] => {
  const index = definitionIndex(term, name);
  const current = term.propertyDefinitions?.[index];
  if (!current) {
    return [];
  }
  const definitionOps = compare(current, updated).map((operation) => ({
    ...operation,
    path: `/propertyDefinitions/${index}${operation.path}`,
  }));
  const currentValues = term.propertyValues?.[name] ?? [];
  const nextValues = values && values.length > 0 ? values : undefined;
  const valueOps =
    values === undefined || isEqual(currentValues, values)
      ? []
      : buildValueOperations(term, name, nextValues);

  return [
    ...(definitionOps.length > 0 ? [guardDefinition(term, index)] : []),
    ...definitionOps,
    ...valueOps,
  ];
};

/** Sets this term's own value; an empty list removes the entry, since values are never inherited. */
export const buildValuePatch = (
  term: Pick<GlossaryTermWithProperties, 'propertyValues'>,
  name: string,
  values: string[]
): Operation[] =>
  buildValueOperations(term, name, values.length > 0 ? values : undefined);

/** Removes the definition; the server drops this term's own entry for it, so deleting needs no value permission. */
export const buildDeletePropertyPatch = (
  term: Pick<GlossaryTermWithProperties, 'propertyDefinitions'>,
  name: string
): Operation[] => {
  const index = definitionIndex(term, name);
  if (index < 0) {
    return [];
  }

  return [
    guardDefinition(term, index),
    { op: 'remove', path: `/propertyDefinitions/${index}` },
  ];
};

/** True when a patch addresses definitions by index, so a stale list can break it. */
export const patchGuardsDefinitions = (patch: Operation[]): boolean =>
  patch.some((operation) => operation.op === 'test');

export const newPropertyRow = (rowId: string): GlossaryTermPropertyRow => ({
  ...EMPTY_PROPERTY_DRAFT,
  rowId,
});

// An untouched row is ignored on submit instead of blocking it.
const isFilledRow = (row: GlossaryTermPropertyRow): boolean =>
  row.entityTypes.length > 0 ||
  [row.displayName, row.value, row.enumValuesText, row.description].some(
    (text) => text.trim() !== ''
  );

/**
 * The create request's property fields from the form rows and the values typed for properties
 * the term gets from above; blank rows and blank values are dropped.
 */
export const buildCreatePropertyFields = (
  rows: GlossaryTermPropertyRow[],
  appliedValues: Record<string, string> = {},
  applied: InheritedPropertyEntry[] = []
): Pick<CreateGlossaryTerm, 'propertyDefinitions' | 'propertyValues'> => {
  const filled = rows.filter(isFilledRow);
  const propertyDefinitions = filled.map((row) => buildPropertyDefinition(row));
  const appliedEntries = applied.flatMap(({ property }) => {
    const values = toPropertyValues(
      property,
      appliedValues[property.name] ?? ''
    );

    return values.length > 0 ? [[property.name, values] as const] : [];
  });
  const ownValues = filled
    .map(
      (row, index) =>
        [
          propertyDefinitions[index].name,
          toPropertyValues(propertyDefinitions[index], row.value),
        ] as const
    )
    .filter(([, values]) => values.length > 0);
  const propertyValues = Object.fromEntries([...appliedEntries, ...ownValues]);

  return {
    ...(propertyDefinitions.length > 0 ? { propertyDefinitions } : {}),
    ...(isEmpty(propertyValues) ? {} : { propertyValues }),
  };
};

export const validatePropertyRows = (
  rows: GlossaryTermPropertyRow[],
  inheritedNames: string[]
): Record<string, GlossaryTermPropertyDraftErrors> => {
  const taken = [...inheritedNames];
  const errors: Record<string, GlossaryTermPropertyDraftErrors> = {};

  rows.filter(isFilledRow).forEach((row) => {
    const rowErrors = validatePropertyDraft({
      draft: row,
      mode: 'new',
      takenNames: taken,
    });
    taken.push(sanitizePropertyName(row.displayName));
    if (!isEmpty(rowErrors)) {
      errors[row.rowId] = rowErrors;
    }
  });

  return errors;
};

/** A value that is malformed, or missing for a required property. */
export const validateAppliedValues = (
  applied: InheritedPropertyEntry[],
  appliedValues: Record<string, string>
): Record<string, GlossaryTermPropertyError> =>
  Object.fromEntries(
    applied.flatMap(({ property }) => {
      const text = appliedValues[property.name] ?? '';
      const error =
        property.required && text.trim() === ''
          ? { key: 'message.glossary-term-property-value-required' }
          : validateValues(property, text);

      return error ? [[property.name, error] as const] : [];
    })
  );

interface SavePatchParams {
  current: Pick<
    GlossaryTermWithProperties,
    'propertyDefinitions' | 'propertyValues'
  >;
  mode: GlossaryTermPropertyMode;
  existing?: GlossaryTermProperty;
  definition: GlossaryTermProperty;
  /** Undefined leaves stored values alone, for a caller who may not edit them. */
  values?: string[];
}

/** The patch for one save of the property modal, built against the latest copy of the owner. */
export const buildPropertySavePatch = ({
  current,
  mode,
  existing,
  definition,
  values,
}: SavePatchParams): Operation[] => {
  if (mode === 'new') {
    return buildAddPropertyPatch(current, definition, values ?? []);
  }
  if (!existing) {
    return [];
  }
  if (mode === 'value') {
    return buildValuePatch(current, existing.name, values ?? []);
  }
  // Fields the form can clear must not survive from the old definition.
  const kept = omit(existing, [
    'description',
    'displayName',
    'enumValues',
    'entityTypes',
    'required',
    'inheritable',
  ]) as GlossaryTermProperty;
  // A definition stored without a label must not gain one just because the form echoes its name.
  const { displayName, ...rest } = definition;
  const keepsNameAsLabel =
    !existing.displayName && displayName === existing.name;

  return buildEditPropertyPatch(
    current,
    existing.name,
    {
      ...kept,
      ...rest,
      ...(keepsNameAsLabel ? {} : { displayName }),
      name: existing.name,
    },
    values
  );
};

interface ImpactParams {
  impact: GlossaryTermPropertyImpact;
  turnsRequiredOn: boolean;
  turnsInheritanceOff: boolean;
}

/** What the confirmation dialog lists, from the server's counts for the property being changed. */
export const toImpactItems = ({
  impact,
  turnsRequiredOn,
  turnsInheritanceOff,
}: ImpactParams): GlossaryTermPropertyImpactItem[] => {
  const items: GlossaryTermPropertyImpactItem[] = [];
  if (turnsRequiredOn && impact.termsMissingValue > 0) {
    items.push({
      kind: 'required',
      count: impact.termsMissingValue,
      sample: impact.termsMissingValueSample,
    });
  }
  if (turnsInheritanceOff && impact.termsWithValues > 0) {
    items.push({
      kind: 'inheritance',
      count: impact.termsWithValues,
      sample: impact.termsWithValuesSample,
    });
  }

  return items;
};
