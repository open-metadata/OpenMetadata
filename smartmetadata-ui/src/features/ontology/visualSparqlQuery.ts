/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

import type { RelationshipType } from '@/api/relationshipTypes';

export type VisualQueryFindKind = 'concepts' | 'metrics' | 'any';

const ONTOLOGY_NAMESPACE = 'https://open-metadata.org/ontology/';

const FIND_KIND_CLASSES: Record<VisualQueryFindKind, string | undefined> = {
  any: undefined,
  concepts: 'om:GlossaryTerm',
  metrics: 'om:Metric',
};

export interface VisualQueryTerm {
  id: string;
  name: string;
  displayName?: string;
  fullyQualifiedName?: string;
  glossaryId?: string;
}

function escapeSparqlLiteral(value: string): string {
  return value.replace(/\\/g, '\\\\').replace(/"/g, '\\"');
}

export function buildVisualSparqlQuery(
  relationType: RelationshipType | undefined,
  target: VisualQueryTerm | undefined,
  findKind: VisualQueryFindKind = 'concepts',
): string {
  const predicate =
    relationType?.rdfPredicate ??
    `${ONTOLOGY_NAMESPACE}${encodeURIComponent(relationType?.name ?? 'relatedTo')}`;
  const findClass = FIND_KIND_CLASSES[findKind];
  const typeFilter = findClass ? `\n  ?concept a ${findClass} .` : '';
  const targetFilter = target?.fullyQualifiedName
    ? `\n  ?target om:fullyQualifiedName "${escapeSparqlLiteral(target.fullyQualifiedName)}" .`
    : '';

  return `PREFIX om: <${ONTOLOGY_NAMESPACE}>

SELECT ?concept ?conceptFqn WHERE {
  ?concept <${predicate}> ?target ;
           om:fullyQualifiedName ?conceptFqn .${typeFilter}${targetFilter}
}
LIMIT 100`;
}
