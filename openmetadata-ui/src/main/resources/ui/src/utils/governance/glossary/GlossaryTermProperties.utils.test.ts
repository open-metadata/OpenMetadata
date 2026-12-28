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

import { applyPatch, deepClone } from 'fast-json-patch';
import { EffectiveGlossaryTermProperty } from '../../../generated/entity/data/glossaryTerm';
import {
  GlossaryTermProperty,
  GlossaryTermPropertyDatatype,
} from '../../../generated/type/glossaryTermProperty';
import {
  GlossaryTermPropertyRow,
  GlossaryTermWithProperties,
  InheritedPropertyEntry,
} from './GlossaryTermProperties.types';
import {
  buildAddPropertyPatch,
  buildCreatePropertyFields,
  buildDeletePropertyPatch,
  buildEditPropertyPatch,
  buildPropertyDefinition,
  buildPropertySavePatch,
  buildValuePatch,
  EMPTY_PROPERTY_DRAFT,
  formatPropertyValue,
  getGlossaryEntries,
  getInheritableEntries,
  getPropertyCounts,
  getPropertySource,
  hasEffectiveProperties,
  isMissingRequiredValue,
  parseEnumValues,
  sanitizePropertyName,
  sortEffectiveProperties,
  toImpactItems,
  validateAppliedValues,
  validatePropertyDraft,
  validatePropertyRows,
  validatePropertyValue,
} from './GlossaryTermProperties.utils';

const ref = (id: string, name: string) => ({
  id,
  name,
  type: 'glossaryTerm',
});

const scope: GlossaryTermProperty = {
  name: 'regulatoryScope',
  displayName: 'Regulatory scope',
  datatype: GlossaryTermPropertyDatatype.Enum,
  enumValues: ['GDPR', 'CCPA'],
};
const retention: GlossaryTermProperty = {
  name: 'retentionDays',
  datatype: GlossaryTermPropertyDatatype.Decimal,
  unit: 'days',
};

const effective = (
  property: GlossaryTermProperty,
  declaredBy: string,
  options: { values?: string[]; termId?: string; type?: string } = {}
): EffectiveGlossaryTermProperty => ({
  property,
  declaredBy: {
    ...ref(declaredBy, declaredBy),
    type: options.type ?? 'glossaryTerm',
  },
  inherited: declaredBy !== options.termId,
  values: options.values ?? [],
});

describe('sanitizePropertyName', () => {
  it.each([
    ['Data owner team', 'Data owner team'],
    ['  Sla / tier  ', 'Sla tier'],
    ['~!Retention: days*', 'Retention days'],
    ['"quoted" \\ name', 'quoted name'],
    ['***', ''],
  ])('turns %j into %j', (input, expected) => {
    expect(sanitizePropertyName(input)).toBe(expected);
  });

  it('caps the name at the schema limit', () => {
    expect(sanitizePropertyName('a'.repeat(300))).toHaveLength(256);
  });
});

describe('parseEnumValues', () => {
  it('trims, drops blanks and keeps the first of duplicates', () => {
    expect(parseEnumValues(' Gold, Silver ,, Gold,Bronze ')).toEqual([
      'Gold',
      'Silver',
      'Bronze',
    ]);
  });
});

describe('validatePropertyValue', () => {
  const check = (datatype: GlossaryTermPropertyDatatype, value: string) =>
    validatePropertyValue({ datatype, enumValues: ['GDPR'] }, value)?.key;

  it('accepts an empty value for every datatype', () => {
    Object.values(GlossaryTermPropertyDatatype).forEach((datatype) =>
      expect(check(datatype, '')).toBeUndefined()
    );
  });

  it.each([
    [GlossaryTermPropertyDatatype.Integer, '365', undefined],
    [
      GlossaryTermPropertyDatatype.Integer,
      '3.5',
      'message.glossary-term-property-invalid-integer',
    ],
    [GlossaryTermPropertyDatatype.Decimal, '-99.95', undefined],
    [GlossaryTermPropertyDatatype.Decimal, '.5', undefined],
    [
      GlossaryTermPropertyDatatype.Decimal,
      '1e3',
      'message.glossary-term-property-invalid-number',
    ],
    [GlossaryTermPropertyDatatype.Boolean, 'true', undefined],
    [
      GlossaryTermPropertyDatatype.Boolean,
      'True',
      'message.glossary-term-property-invalid-boolean',
    ],
    [GlossaryTermPropertyDatatype.Date, '2026-11-12', undefined],
    [
      GlossaryTermPropertyDatatype.Date,
      '2026-02-30',
      'message.glossary-term-property-invalid-date',
    ],
    [GlossaryTermPropertyDatatype.DateTime, '2026-11-12T09:30:00Z', undefined],
    [
      GlossaryTermPropertyDatatype.DateTime,
      '2026-11-12',
      'message.glossary-term-property-invalid-date-time',
    ],
    [GlossaryTermPropertyDatatype.Enum, 'GDPR', undefined],
    [
      GlossaryTermPropertyDatatype.Enum,
      'HIPAA',
      'message.glossary-term-property-invalid-enum',
    ],
    [GlossaryTermPropertyDatatype.URL, 'https://example.com/a?b=1', undefined],
    [
      GlossaryTermPropertyDatatype.URL,
      'ftp://example.com',
      'message.url-must-use-http-or-https',
    ],
    [
      GlossaryTermPropertyDatatype.URL,
      'example.com',
      'message.url-must-use-http-or-https',
    ],
  ])('%s with %j gives %j', (datatype, value, expected) => {
    expect(check(datatype, value)).toBe(expected);
  });

  it('rejects a value over the server length limit', () => {
    expect(check(GlossaryTermPropertyDatatype.String, 'x'.repeat(2049))).toBe(
      'message.glossary-term-property-value-too-long'
    );
  });
});

describe('validatePropertyDraft', () => {
  const draft = {
    ...EMPTY_PROPERTY_DRAFT,
    displayName: 'Sla tier',
    datatype: GlossaryTermPropertyDatatype.Enum,
    enumValuesText: 'Gold, Silver',
  };

  it('passes a complete new enum property', () => {
    expect(
      validatePropertyDraft({ draft, mode: 'new', takenNames: [] })
    ).toEqual({});
  });

  it('flags a name that sanitizes to nothing', () => {
    expect(
      validatePropertyDraft({
        draft: { ...draft, displayName: '***' },
        mode: 'new',
        takenNames: [],
      }).displayName?.key
    ).toBe('message.glossary-term-property-name-required');
  });

  it('flags a name an own or inherited property already uses, ignoring case', () => {
    expect(
      validatePropertyDraft({
        draft,
        mode: 'new',
        takenNames: ['SLA TIER'],
      }).displayName?.key
    ).toBe('message.glossary-term-property-name-exists');
  });

  it('requires two allowed values for an enum', () => {
    expect(
      validatePropertyDraft({
        draft: { ...draft, enumValuesText: 'Gold' },
        mode: 'new',
        takenNames: [],
      }).enumValues?.key
    ).toBe('message.glossary-term-property-enum-minimum');
  });

  it('checks the value against the typed allowed values', () => {
    expect(
      validatePropertyDraft({
        draft: { ...draft, value: 'Bronze' },
        mode: 'new',
        takenNames: [],
      }).value?.key
    ).toBe('message.glossary-term-property-invalid-enum');
  });

  it('validates a value against the stored definition enum, not the draft', () => {
    expect(
      validatePropertyDraft({
        draft: { ...EMPTY_PROPERTY_DRAFT, value: 'HIPAA' },
        mode: 'value',
        takenNames: [],
        existing: scope,
      }).value?.key
    ).toBe('message.glossary-term-property-invalid-enum');
    expect(
      validatePropertyDraft({
        draft: { ...EMPTY_PROPERTY_DRAFT, value: 'CCPA' },
        mode: 'value',
        takenNames: [],
        existing: scope,
      })
    ).toEqual({});
  });

  it('asks for a value when the property is required, and for entity types on a reference', () => {
    expect(
      validatePropertyDraft({
        draft: { ...EMPTY_PROPERTY_DRAFT, displayName: 'Steward', value: ' ' },
        mode: 'new',
        takenNames: [],
        requiresValue: true,
      }).value?.key
    ).toBe('message.glossary-term-property-value-required');
    expect(
      validatePropertyDraft({
        draft: {
          ...EMPTY_PROPERTY_DRAFT,
          displayName: 'Steward',
          datatype: GlossaryTermPropertyDatatype.EntityReference,
        },
        mode: 'new',
        takenNames: [],
      }).entityTypes?.key
    ).toBe('message.glossary-term-property-entity-types-required');
  });

  it('allows a markdown value past the plain value limit but not past its own', () => {
    const markdown = {
      ...EMPTY_PROPERTY_DRAFT,
      displayName: 'Notes',
      datatype: GlossaryTermPropertyDatatype.Markdown,
    };

    expect(
      validatePropertyDraft({
        draft: { ...markdown, value: 'a'.repeat(5000) },
        mode: 'new',
        takenNames: [],
      })
    ).toEqual({});
    expect(
      validatePropertyDraft({
        draft: { ...markdown, value: 'a'.repeat(65537) },
        mode: 'new',
        takenNames: [],
      }).value?.values
    ).toEqual({ max: 65536 });
    expect(
      validatePropertyDraft({
        draft: {
          ...EMPTY_PROPERTY_DRAFT,
          displayName: 'Plain',
          value: 'a'.repeat(2049),
        },
        mode: 'new',
        takenNames: [],
      }).value?.values
    ).toEqual({ max: 2048 });
  });
});

describe('buildPropertyDefinition', () => {
  it('stores required, an off inheritance switch, entity types and a list flag only when set', () => {
    const draft = {
      ...EMPTY_PROPERTY_DRAFT,
      displayName: 'Steward',
      datatype: GlossaryTermPropertyDatatype.EntityReference,
      entityTypes: ['user', 'team'],
      multiValued: true,
      required: true,
      inheritable: false,
    };

    expect(buildPropertyDefinition(draft)).toEqual({
      name: 'Steward',
      displayName: 'Steward',
      datatype: 'entityReference',
      entityTypes: ['user', 'team'],
      multiValued: true,
      required: true,
      inheritable: false,
    });
    expect(buildPropertyDefinition(draft, true)).not.toHaveProperty(
      'inheritable'
    );
    expect(
      buildPropertyDefinition({ ...EMPTY_PROPERTY_DRAFT, displayName: 'Plain' })
    ).toEqual({ name: 'Plain', displayName: 'Plain', datatype: 'string' });
  });

  it('drops a list flag the datatype does not allow', () => {
    expect(
      buildPropertyDefinition({
        ...EMPTY_PROPERTY_DRAFT,
        displayName: 'Count',
        datatype: GlossaryTermPropertyDatatype.Decimal,
        multiValued: true,
      })
    ).not.toHaveProperty('multiValued');
  });

  it('derives the name from the label and leaves inheritable to the server', () => {
    expect(
      buildPropertyDefinition({
        ...EMPTY_PROPERTY_DRAFT,
        displayName: ' Sla / tier ',
        datatype: GlossaryTermPropertyDatatype.Enum,
        enumValuesText: 'Gold,Silver',
        description: ' The tier ',
      })
    ).toEqual({
      name: 'Sla tier',
      displayName: 'Sla / tier',
      datatype: 'enum',
      enumValues: ['Gold', 'Silver'],
      description: 'The tier',
    });
  });

  it('drops allowed values typed before the type changed away from enum', () => {
    expect(
      buildPropertyDefinition({
        ...EMPTY_PROPERTY_DRAFT,
        displayName: 'Owner',
        enumValuesText: 'a,b',
      })
    ).toEqual({ name: 'Owner', displayName: 'Owner', datatype: 'string' });
  });
});

describe('getPropertySource', () => {
  it('labels an own property as declared', () => {
    expect(
      getPropertySource(
        effective(retention, 'Customer', { termId: 'Customer' })
      )
    ).toEqual({ kind: 'declared' });
  });

  it('labels a property from an ancestor with the declaring term', () => {
    expect(getPropertySource(effective(scope, 'Customer'))).toEqual({
      kind: 'ancestor',
      from: 'Customer',
    });
  });

  it('labels a property the glossary declares', () => {
    expect(
      getPropertySource(effective(scope, 'Sales', { type: 'glossary' }))
    ).toEqual({ kind: 'glossary' });
  });
});

describe('required values', () => {
  const required = { ...retention, required: true };

  it('is missing only when a required property stores no value', () => {
    expect(isMissingRequiredValue({ property: required, values: [] })).toBe(
      true
    );
    expect(isMissingRequiredValue({ property: required, values: ['1'] })).toBe(
      false
    );
    expect(isMissingRequiredValue({ property: retention, values: [] })).toBe(
      false
    );
  });

  it('flags a required applied property left blank and a malformed value', () => {
    const applied = [
      { property: required, declaredBy: ref('g', 'Sales') },
      { property: scope, declaredBy: ref('g', 'Sales') },
    ];

    expect(validateAppliedValues(applied, {})).toEqual({
      retentionDays: { key: 'message.glossary-term-property-value-required' },
    });
    expect(
      validateAppliedValues(applied, {
        retentionDays: '9',
        regulatoryScope: 'X',
      })
    ).toEqual({
      regulatoryScope: { key: 'message.glossary-term-property-invalid-enum' },
    });
  });

  it('gives a top-level term the glossary definitions with the glossary as source', () => {
    expect(getGlossaryEntries(ref('g', 'Sales'), [scope])).toEqual([
      { property: scope, declaredBy: ref('g', 'Sales') },
    ]);
  });
});

describe('property lists', () => {
  const own = effective(retention, 'Phone', { termId: 'Phone' });
  const inherited = effective(scope, 'Customer');
  const fromGlossary = effective(
    { ...retention, name: 'steward', required: true },
    'Sales',
    { type: 'glossary' }
  );

  it('counts sources, set values and missing required values', () => {
    expect(
      getPropertyCounts([
        inherited,
        { ...own, values: ['1'] },
        own,
        fromGlossary,
      ])
    ).toEqual({
      own: 2,
      fromTerms: 1,
      fromGlossary: 1,
      set: 1,
      missing: 1,
    });
    expect(getPropertyCounts(undefined)).toEqual({
      own: 0,
      fromTerms: 0,
      fromGlossary: 0,
      set: 0,
      missing: 0,
    });
  });

  it('lists glossary properties first, then ancestors, then own', () => {
    expect(sortEffectiveProperties([own, inherited, fromGlossary])).toEqual([
      fromGlossary,
      inherited,
      own,
    ]);
  });

  it('keeps only inheritable entries for a child term preview', () => {
    const notInheritable = effective(
      { ...retention, name: 'private', inheritable: false },
      'Customer'
    );

    expect(
      getInheritableEntries([inherited, notInheritable]).map(
        (entry) => entry.property.name
      )
    ).toEqual(['regulatoryScope']);
  });

  it('formats values with units and translated booleans', () => {
    const translate = (key: string) => `t:${key}`;

    expect(formatPropertyValue(retention, ['365'], translate)).toBe('365 days');
    expect(
      formatPropertyValue(
        { datatype: GlossaryTermPropertyDatatype.Boolean },
        ['true', 'false'],
        translate
      )
    ).toBe('t:label.true-value, t:label.false-value');
    expect(formatPropertyValue(retention, [], translate)).toBeUndefined();
  });
});

describe('patch builders', () => {
  it('appends the first definition and sets the value key even when the copy has none', () => {
    expect(buildAddPropertyPatch({}, retention, ['365'])).toEqual([
      { op: 'add', path: '/propertyDefinitions/-', value: retention },
      { op: 'add', path: '/propertyValues/retentionDays', value: ['365'] },
    ]);
  });

  it('keeps both saves of two editors who read the term with no properties', () => {
    const staleCopy = {};
    const first = buildAddPropertyPatch(staleCopy, scope, ['GDPR']);
    const second = buildAddPropertyPatch(staleCopy, retention, ['365']);
    // The server holds the first save, with the containers it creates for the first write.
    const afterFirst = applyPatch(
      { propertyDefinitions: [], propertyValues: {} },
      deepClone(first)
    ).newDocument;

    expect(applyPatch(afterFirst, deepClone(second)).newDocument).toEqual({
      propertyDefinitions: [scope, retention],
      propertyValues: { regulatoryScope: ['GDPR'], retentionDays: ['365'] },
    });
  });

  it('keeps both values of two editors who read the term with no values', () => {
    const staleCopy = {
      propertyDefinitions: [scope, retention],
      propertyValues: undefined,
    };
    const afterFirst = applyPatch(
      { ...staleCopy, propertyValues: {} },
      deepClone(buildValuePatch(staleCopy, 'regulatoryScope', ['GDPR']))
    ).newDocument;

    expect(
      applyPatch(
        afterFirst,
        deepClone(buildValuePatch(staleCopy, 'retentionDays', ['365']))
      ).newDocument.propertyValues
    ).toEqual({ regulatoryScope: ['GDPR'], retentionDays: ['365'] });
  });

  it('appends a definition and sets its value key when maps exist', () => {
    expect(
      buildAddPropertyPatch(
        {
          propertyDefinitions: [scope],
          propertyValues: { regulatoryScope: ['GDPR'] },
        },
        retention,
        ['365']
      )
    ).toEqual([
      { op: 'add', path: '/propertyDefinitions/-', value: retention },
      { op: 'add', path: '/propertyValues/retentionDays', value: ['365'] },
    ]);
  });

  it('adds a definition without a value entry when no value was given', () => {
    expect(
      buildAddPropertyPatch({ propertyDefinitions: [scope] }, retention, [])
    ).toEqual([
      { op: 'add', path: '/propertyDefinitions/-', value: retention },
    ]);
  });

  it('edits a label behind a test on the definition name', () => {
    expect(
      buildEditPropertyPatch(
        { propertyDefinitions: [scope, retention] },
        'retentionDays',
        { ...retention, displayName: 'Retention' },
        []
      )
    ).toEqual([
      {
        op: 'test',
        path: '/propertyDefinitions/1/name',
        value: 'retentionDays',
      },
      {
        op: 'add',
        path: '/propertyDefinitions/1/displayName',
        value: 'Retention',
      },
    ]);
  });

  it('removes a cleared description and an emptied value on edit', () => {
    expect(
      buildEditPropertyPatch(
        {
          propertyDefinitions: [{ ...retention, description: 'old' }],
          propertyValues: { retentionDays: ['365'] },
        },
        'retentionDays',
        retention,
        []
      )
    ).toEqual([
      {
        op: 'test',
        path: '/propertyDefinitions/0/name',
        value: 'retentionDays',
      },
      { op: 'remove', path: '/propertyDefinitions/0/description' },
      { op: 'remove', path: '/propertyValues/retentionDays' },
    ]);
  });

  it('sends no operation when an edit changes nothing', () => {
    expect(
      buildEditPropertyPatch(
        {
          propertyDefinitions: [retention],
          propertyValues: { retentionDays: ['365'] },
        },
        'retentionDays',
        retention,
        ['365']
      )
    ).toEqual([]);
  });

  it('sets a value, and removes the key when the list is empty', () => {
    expect(
      buildValuePatch({ propertyValues: { other: ['x'] } }, 'regulatoryScope', [
        'CCPA',
      ])
    ).toEqual([
      { op: 'add', path: '/propertyValues/regulatoryScope', value: ['CCPA'] },
    ]);
    expect(
      buildValuePatch(
        { propertyValues: { regulatoryScope: ['CCPA'] } },
        'regulatoryScope',
        []
      )
    ).toEqual([{ op: 'remove', path: '/propertyValues/regulatoryScope' }]);
    expect(buildValuePatch({}, 'regulatoryScope', [])).toEqual([]);
  });

  it('leaves stored values alone on a definition edit when no values are passed', () => {
    expect(
      buildEditPropertyPatch(
        {
          propertyDefinitions: [retention],
          propertyValues: { retentionDays: ['365'] },
        },
        'retentionDays',
        { ...retention, required: true }
      )
    ).toEqual([
      {
        op: 'test',
        path: '/propertyDefinitions/0/name',
        value: 'retentionDays',
      },
      { op: 'add', path: '/propertyDefinitions/0/required', value: true },
    ]);
  });

  it('deletes a definition without touching the values, which the server drops', () => {
    const term: Pick<
      GlossaryTermWithProperties,
      'propertyDefinitions' | 'propertyValues'
    > = {
      propertyDefinitions: [scope, retention],
      propertyValues: { retentionDays: ['365'], regulatoryScope: ['GDPR'] },
    };

    expect(buildDeletePropertyPatch(term, 'retentionDays')).toEqual([
      {
        op: 'test',
        path: '/propertyDefinitions/1/name',
        value: 'retentionDays',
      },
      { op: 'remove', path: '/propertyDefinitions/1' },
    ]);
  });

  it('builds nothing for a property the term does not declare', () => {
    expect(
      buildDeletePropertyPatch({ propertyDefinitions: [scope] }, 'nope')
    ).toEqual([]);
  });
});

describe('create form rows', () => {
  const row = (
    changes: Partial<GlossaryTermPropertyRow>
  ): GlossaryTermPropertyRow => ({
    ...EMPTY_PROPERTY_DRAFT,
    rowId: changes.displayName ?? 'row',
    ...changes,
  });

  it('builds definitions and only the values that were filled in', () => {
    expect(
      buildCreatePropertyFields([
        row({ displayName: 'Owner team', value: 'Payments' }),
        row({
          displayName: 'Sla tier',
          datatype: GlossaryTermPropertyDatatype.Enum,
          enumValuesText: 'Gold, Silver',
        }),
        row({}),
      ])
    ).toEqual({
      propertyDefinitions: [
        { name: 'Owner team', displayName: 'Owner team', datatype: 'string' },
        {
          name: 'Sla tier',
          displayName: 'Sla tier',
          datatype: 'enum',
          enumValues: ['Gold', 'Silver'],
        },
      ],
      propertyValues: { 'Owner team': ['Payments'] },
    });
  });

  it('sends values for properties from above beside the new rows and drops blank ones', () => {
    const inherited = [
      { property: { name: 'region', datatype: 'string' } },
      { property: { name: 'tier', datatype: 'string' } },
    ] as unknown as InheritedPropertyEntry[];

    expect(
      buildCreatePropertyFields(
        [row({ displayName: 'Owner team', value: 'Payments' })],
        { region: 'EU', tier: '' },
        inherited
      )
    ).toEqual({
      propertyDefinitions: [
        { name: 'Owner team', displayName: 'Owner team', datatype: 'string' },
      ],
      propertyValues: { region: ['EU'], 'Owner team': ['Payments'] },
    });
    expect(buildCreatePropertyFields([], { region: 'EU' }, inherited)).toEqual({
      propertyValues: { region: ['EU'] },
    });
  });

  it('sends nothing for untouched rows', () => {
    expect(buildCreatePropertyFields([row({})])).toEqual({});
  });

  it('flags duplicates between rows and against inherited names, skipping blank rows', () => {
    const errors = validatePropertyRows(
      [
        row({ displayName: 'Owner team', rowId: 'a' }),
        row({ displayName: 'owner team', rowId: 'b' }),
        row({ displayName: 'Regulatory scope', rowId: 'c' }),
        row({ rowId: 'blank' }),
      ],
      ['Regulatory scope']
    );

    expect(Object.keys(errors).sort()).toEqual(['b', 'c']);
    expect(errors.b.displayName?.key).toBe(
      'message.glossary-term-property-name-exists'
    );
  });
});

describe('toImpactItems', () => {
  const sample = [ref('a', 'A')];
  const impact = {
    termsWithValues: 2,
    termsWithValuesSample: sample,
    termsMissingValue: 3,
    termsMissingValueSample: sample,
  };

  it('lists only the impacts the change triggers, with the server counts', () => {
    expect(
      toImpactItems({
        impact,
        turnsRequiredOn: true,
        turnsInheritanceOff: false,
      })
    ).toEqual([{ kind: 'required', count: 3, sample }]);
    expect(
      toImpactItems({
        impact,
        turnsRequiredOn: true,
        turnsInheritanceOff: true,
      })
    ).toEqual([
      { kind: 'required', count: 3, sample },
      { kind: 'inheritance', count: 2, sample },
    ]);
  });

  it('lists nothing when no term is affected', () => {
    expect(
      toImpactItems({
        impact: { ...impact, termsWithValues: 0, termsMissingValue: 0 },
        turnsRequiredOn: true,
        turnsInheritanceOff: true,
      })
    ).toEqual([]);
  });
});

describe('buildPropertySavePatch', () => {
  const current = { propertyDefinitions: [retention] };

  it('does not add a label just because the form echoes the name', () => {
    expect(
      buildPropertySavePatch({
        current,
        mode: 'edit',
        existing: retention,
        definition: {
          ...retention,
          displayName: 'retentionDays',
          required: true,
        },
      })
    ).toEqual([
      {
        op: 'test',
        path: '/propertyDefinitions/0/name',
        value: 'retentionDays',
      },
      { op: 'add', path: '/propertyDefinitions/0/required', value: true },
    ]);
  });

  it('writes a value only in value mode and leaves the definition alone', () => {
    expect(
      buildPropertySavePatch({
        current,
        mode: 'value',
        existing: retention,
        definition: retention,
        values: ['9'],
      })
    ).toEqual([
      { op: 'add', path: '/propertyValues/retentionDays', value: ['9'] },
    ]);
  });
});

describe('hasEffectiveProperties', () => {
  const property = effective(retention, 'Sales');

  it('is false when no term, at any depth, has a property', () => {
    expect(hasEffectiveProperties([])).toBe(false);
    expect(
      hasEffectiveProperties([
        { effectiveProperties: [], children: [{ children: [{}] }] },
      ])
    ).toBe(false);
  });

  it('is true when a term or a nested child has a property', () => {
    expect(
      hasEffectiveProperties([{}, { effectiveProperties: [property] }])
    ).toBe(true);
    expect(
      hasEffectiveProperties([
        { children: [{ effectiveProperties: [property] }] },
      ])
    ).toBe(true);
  });
});
