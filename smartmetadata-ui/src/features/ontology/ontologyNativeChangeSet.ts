/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

/**
 * Official OntologyNativeChangeSet.utils.ts `buildNewClassChangeSet` /
 * `NewClassDraft` / `OwnPropertyDraft`. Vue types and the already-landed
 * `useOntologyChangeSetApply` are used; the operation graph is official.
 */
import type { EntityRef } from '@/types/api';
import type { Ontology } from '@/types/ontology';
import type {
  CreateOntologyChangeSetRequest,
  OntologyChangeOperation,
} from '@/types/ontologyEdit';
import { uuidV5 } from './uuidV5';

export type StudioDatatype =
  | 'string'
  | 'integer'
  | 'decimal'
  | 'boolean'
  | 'date'
  | 'dateTime'
  | 'enum';

export const STUDIO_DATATYPES: readonly Exclude<StudioDatatype, 'enum'>[] = [
  'string',
  'integer',
  'decimal',
  'boolean',
  'date',
  'dateTime',
];

export const STUDIO_DATATYPE_OPTIONS: readonly (StudioDatatype | 'object')[] = [
  'string',
  'integer',
  'decimal',
  'boolean',
  'date',
  'dateTime',
  'enum',
  'object',
];

export type OwnPropertyDraft = { name: string; isIdentifier: boolean } & (
  | { kind: 'object'; rangeIri: string }
  | { kind: 'enum'; values: string[] }
  | { kind: 'data'; datatype: Exclude<StudioDatatype, 'enum'> }
);

export interface NewClassDraft {
  label: string;
  localName: string;
  synonyms: string[];
  description: string;
  definitionSource: string;
  parentIris: string[];
  equivalentIris: string[];
  disjointIris: string[];
  abstract: boolean;
  owners: EntityRef[];
  ownProperties: OwnPropertyDraft[];
}

export const buildNewClassChangeSet = (
  ontology: Ontology,
  draft: NewClassDraft,
  attemptName: string,
  workingRevision: number,
): CreateOntologyChangeSetRequest => {
  const namespace = ontology.namespace ?? '';
  const fqn = ontology.fullyQualifiedName ?? ontology.name;
  const iri = namespace + draft.localName.trim();
  const owner = {
    id: ontology.id,
    type: 'ontology',
    fullyQualifiedName: fqn,
  };
  const id = (key: string) => uuidV5(`${attemptName}:${key}`);
  const localName = draft.localName.trim();
  const operations: OntologyChangeOperation[] = [
    {
      id: id('concept-operation'),
      operationType: 'UPSERT_CONCEPT',
      state: 'ACTIVE',
      concept: {
        id: id('concept'),
        name: localName,
        fullyQualifiedName: `${fqn}.${localName}`,
        iri,
        ontology: owner,
        conceptType: 'OWL_CLASS',
        displayName: draft.label.trim(),
        synonyms: [...new Set(draft.synonyms)],
        description: draft.description.trim() || undefined,
        definitionSource: draft.definitionSource.trim() || undefined,
        abstract: draft.abstract,
        owners: draft.owners,
      },
    },
  ];
  draft.ownProperties.forEach((property, index) => {
    const name = property.name.trim();
    operations.push({
      id: id(`property-operation-${index}`),
      operationType: 'UPSERT_PROPERTY',
      state: 'ACTIVE',
      property: {
        id: id(`property-${index}`),
        name,
        fullyQualifiedName: `${fqn}.${name}`,
        iri: namespace + name,
        ontology: owner,
        displayName: name,
        kind: property.kind === 'object' ? 'OBJECT' : 'DATA',
        domain: [iri],
        range:
          property.kind === 'object'
            ? [property.rangeIri]
            : [`http://www.w3.org/2001/XMLSchema#${property.kind === 'enum' ? 'string' : property.datatype}`],
        isIdentifier: property.isIdentifier,
        ...(property.kind === 'enum'
          ? {
              enumValues: property.values.map((value) => ({
                value,
                datatypeIri: 'http://www.w3.org/2001/XMLSchema#string',
              })),
            }
          : {}),
      },
    });
  });
  const axioms: Array<['SUBCLASS_OF' | 'EQUIVALENT_CLASS' | 'DISJOINT_WITH', string[]]> = [
    ['SUBCLASS_OF', draft.parentIris],
    ['EQUIVALENT_CLASS', draft.equivalentIris],
    ['DISJOINT_WITH', draft.disjointIris],
  ];
  axioms.forEach(([axiomType, targets]) =>
    [...new Set(targets)].forEach((targetIri) => {
      const key = `${axiomType}:${targetIri}`;
      const name = id(key);
      operations.push({
        id: id(`operation-${key}`),
        operationType: 'UPSERT_AXIOM',
        state: 'ACTIVE',
        axiom: {
          id: name,
          name,
          fullyQualifiedName: `${fqn}.${name}`,
          displayName: draft.label.trim(),
          description: '',
          ontology: owner,
          axiomType,
          subjectIri: iri,
          expressions: [{ kind: 'NAMED_CLASS', classIri: targetIri }],
          provenance: 'Manual',
        },
      });
    }),
  );

  return {
    name: attemptName,
    displayName: draft.label.trim(),
    description: draft.description.trim(),
    ontology: fqn,
    baseWorkingRevision: workingRevision,
    owners: draft.owners.map((item) => ({ id: item.id, type: item.type })),
    operations,
    undoCursor: operations.length,
  };
};
