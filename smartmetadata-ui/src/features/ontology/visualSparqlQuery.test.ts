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
import { buildVisualSparqlQuery } from './visualSparqlQuery';

describe('buildVisualSparqlQuery', () => {
  it('builds the official Find-concepts query with a predicate and target FQN', () => {
    const query = buildVisualSparqlQuery(
      { name: 'relatedTo', rdfPredicate: 'https://open-metadata.org/ontology/relatedTo' } as never,
      { id: 't1', name: 'Order', fullyQualifiedName: 'Sales.Order' },
      'concepts',
    );
    expect(query).toContain('om:GlossaryTerm');
    expect(query).toContain('https://open-metadata.org/ontology/relatedTo');
    expect(query).toContain('Sales.Order');
  });

  it('leaves the type filter open for official any-term finds', () => {
    const query = buildVisualSparqlQuery(undefined, undefined, 'any');
    expect(query).not.toContain('om:GlossaryTerm');
    expect(query).toContain('relatedTo');
  });
});
