/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { describe, expect, it } from 'vitest';
import { buildNewClassChangeSet, type NewClassDraft } from './ontologyNativeChangeSet';
import { uuidV5 } from './uuidV5';

const ontology = {
  id: 'o1',
  name: 'sales-ontology',
  fullyQualifiedName: 'sales-ontology',
  namespace: 'https://example.com/sales#',
  owners: [],
  reviewers: [],
};

const draft: NewClassDraft = {
  label: 'Preferred Customer',
  localName: 'PreferredCustomer',
  synonyms: ['VIP', 'VIP'],
  description: 'A returning buyer',
  definitionSource: 'https://example.com/source',
  parentIris: ['https://example.com/sales#Customer', 'https://example.com/sales#Customer'],
  equivalentIris: ['https://example.com/sales#Client'],
  disjointIris: [],
  abstract: true,
  owners: [{ id: 'u1', type: 'user', name: 'alice' }],
  ownProperties: [
    { name: 'loyaltyId', isIdentifier: true, kind: 'data', datatype: 'string' },
    { name: 'account', isIdentifier: false, kind: 'object', rangeIri: 'https://example.com/sales#Account' },
    { name: 'tier', isIdentifier: false, kind: 'enum', values: ['silver', 'gold'] },
  ],
};

describe('buildNewClassChangeSet', () => {
  it('builds the official UPSERT_CONCEPT / property / axiom plan with deterministic ids', () => {
    const plan = buildNewClassChangeSet(ontology, draft, 'class-abc', 7);
    expect(plan.name).toBe('class-abc');
    expect(plan.displayName).toBe('Preferred Customer');
    expect(plan.description).toBe('A returning buyer');
    expect(plan.ontology).toBe('sales-ontology');
    expect(plan.baseWorkingRevision).toBe(7);
    expect(plan.undoCursor).toBe(plan.operations?.length);
    expect(plan.operations?.[0]).toMatchObject({
      id: uuidV5('class-abc:concept-operation'),
      operationType: 'UPSERT_CONCEPT',
      state: 'ACTIVE',
      concept: {
        id: uuidV5('class-abc:concept'),
        name: 'PreferredCustomer',
        iri: 'https://example.com/sales#PreferredCustomer',
        conceptType: 'OWL_CLASS',
        displayName: 'Preferred Customer',
        synonyms: ['VIP'],
        definitionSource: 'https://example.com/source',
        abstract: true,
      },
    });
    expect(plan.operations?.map((item) => item.operationType)).toEqual([
      'UPSERT_CONCEPT',
      'UPSERT_PROPERTY',
      'UPSERT_PROPERTY',
      'UPSERT_PROPERTY',
      'UPSERT_AXIOM',
      'UPSERT_AXIOM',
    ]);
    expect(plan.operations?.[1]?.property).toMatchObject({
      kind: 'DATA',
      domain: ['https://example.com/sales#PreferredCustomer'],
      range: ['http://www.w3.org/2001/XMLSchema#string'],
      isIdentifier: true,
    });
    expect(plan.operations?.[2]?.property).toMatchObject({
      kind: 'OBJECT',
      range: ['https://example.com/sales#Account'],
    });
    expect(plan.operations?.[3]?.property).toMatchObject({
      kind: 'DATA',
      enumValues: [
        { value: 'silver', datatypeIri: 'http://www.w3.org/2001/XMLSchema#string' },
        { value: 'gold', datatypeIri: 'http://www.w3.org/2001/XMLSchema#string' },
      ],
    });
    expect(plan.operations?.[4]?.axiom).toMatchObject({
      axiomType: 'SUBCLASS_OF',
      subjectIri: 'https://example.com/sales#PreferredCustomer',
      expressions: [{ kind: 'NAMED_CLASS', classIri: 'https://example.com/sales#Customer' }],
    });
    expect(plan.operations?.[5]?.axiom).toMatchObject({
      axiomType: 'EQUIVALENT_CLASS',
      expressions: [{ kind: 'NAMED_CLASS', classIri: 'https://example.com/sales#Client' }],
    });
  });
});
