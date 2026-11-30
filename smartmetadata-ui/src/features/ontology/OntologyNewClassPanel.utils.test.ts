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
import {
  classLocalName,
  isValidClassIdentity,
  isValidLocalName,
  placeNewClass,
} from './OntologyNewClassPanel.utils';
import type { OntologyStudioModel } from './ontologyGraph';

const model: OntologyStudioModel = {
  ontology: { id: 'o1', name: 'sales', fullyQualifiedName: 'sales', namespace: 'https://example.com/sales#', owners: [], reviewers: [] },
  concepts: [{ id: 'c1', name: 'Customer', iri: 'https://example.com/sales#Customer', owners: [] }],
  properties: [],
  axioms: [],
};

describe('OntologyNewClassPanel.utils', () => {
  it('derives and validates official local names', () => {
    expect(classLocalName('preferred customer')).toBe('PreferredCustomer');
    expect(isValidLocalName('PreferredCustomer')).toBe(true);
    expect(isValidLocalName('1bad')).toBe(false);
    expect(isValidClassIdentity(model, 'Preferred Customer', 'PreferredCustomer', '')).toBe(true);
    expect(isValidClassIdentity(model, 'Customer', 'Customer', '')).toBe(false);
  });

  it('places the new class to the right of captured positions', () => {
    const placed = placeNewClass({ c1: { x: 10, y: 20 } }, [{ id: 'c1' }], 'c2');
    expect(placed?.c1).toEqual({ x: 10, y: 20 });
    expect(placed?.c2?.x).toBeGreaterThan(10);
    expect(placeNewClass({}, [{ id: 'c1' }], 'c2')).toBeUndefined();
  });
});
