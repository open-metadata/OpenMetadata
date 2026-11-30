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
 * Official OntologyNewClassPanel.utils.ts. Placement sizes are the
 * official MODEL_NODE_MAX_WIDTH / NODE_HEIGHT (NODE_PADDING_V = 9).
 */
import { isAbsoluteOntologyIri } from './ontologyAuthoring';
import { getConceptAncestors } from './ontologyInspector';
import { getModelRelations, type OntologyStudioModel } from './ontologyGraph';
import type { OwnPropertyDraft, StudioDatatype } from './ontologyNativeChangeSet';

/** Official graphConfig MODEL_NODE_MAX_WIDTH. */
export const MODEL_NODE_MAX_WIDTH = 150;
/** Official graphConfig NODE_HEIGHT = 2 * NODE_PADDING_V + 18. */
export const NODE_HEIGHT = 36;

export const classLocalName = (label: string): string =>
  label
    .trim()
    .split(/[^\p{L}\p{N}_]+/u)
    .filter(Boolean)
    .map((word) => word[0]!.toLocaleUpperCase() + word.slice(1))
    .join('');

export const distinctChipValues = (values: readonly string[]): string[] => [
  ...new Set(values.map((value) => value.trim()).filter(Boolean)),
];

export const isValidLocalName = (name: string): boolean => /^[\p{L}_][\p{L}\p{N}_-]*$/u.test(name);

export const inheritedClassProperties = (model: OntologyStudioModel, parentIris: readonly string[]) => {
  const relations = getModelRelations(model);
  const parents = model.concepts.filter((concept) => concept.iri && parentIris.includes(concept.iri));
  const ancestors = new Set(
    parents.flatMap((parent) => [
      parent.id,
      ...getConceptAncestors(relations, parent.id, model.concepts).map((concept) => concept.id),
    ]),
  );

  return model.properties.flatMap((property) => {
    const domains = property.domainIris ?? (property.domain ? [property.domain] : []);
    const parent = model.concepts.find(
      (concept) => concept.iri && ancestors.has(concept.id) && domains.includes(concept.iri),
    );
    return parent ? [{ property, parent }] : [];
  });
};

export const placeNewClass = (
  positions: Record<string, { x: number; y: number }>,
  nodes: readonly { id: string }[],
  newId: string,
): Record<string, { x: number; y: number }> | undefined => {
  if (
    nodes.some(
      (node) =>
        !positions[node.id] ||
        !Number.isFinite(positions[node.id]!.x) ||
        !Number.isFinite(positions[node.id]!.y),
    )
  ) {
    return undefined;
  }
  const width = MODEL_NODE_MAX_WIDTH;
  const height = NODE_HEIGHT;
  const existing = nodes.map((node) => positions[node.id]!);
  const gutter = 32;
  const right = Math.max(0, ...existing.map((point) => point.x + width / 2));
  const top = Math.min(0, ...existing.map((point) => point.y - height / 2));
  const candidates = Array.from({ length: 8 }, (_, index) => ({
    x: right + width / 2 + gutter,
    y: top + height / 2 + index * (height + gutter),
  }));
  const free =
    candidates.find((point) =>
      existing.every(
        (old) => Math.abs(old.x - point.x) > width + gutter || Math.abs(old.y - point.y) > height + gutter,
      ),
    ) ?? { x: right + width / 2 + 2 * gutter, y: top + height / 2 };

  return { ...positions, [newId]: free };
};

export const isAvailableClassName = (model: OntologyStudioModel, name: string): boolean => {
  const iri = (model.ontology.namespace ?? '') + name;
  return (
    isValidLocalName(name) &&
    ![...model.concepts, ...model.properties].some((definition) => definition.iri === iri)
  );
};

export const isValidClassIdentity = (
  model: OntologyStudioModel,
  label: string,
  localName: string,
  source: string,
): boolean =>
  [Boolean(label.trim()), isAvailableClassName(model, localName), !source.trim() || isAbsoluteOntologyIri(source.trim())].every(
    Boolean,
  );

export interface NewPropertyInput {
  name: string;
  datatype: StudioDatatype | 'object';
  range: string;
  isIdentifier: boolean;
  values: string[];
}

export const isValidOwnProperty = (
  model: OntologyStudioModel,
  properties: OwnPropertyDraft[],
  localName: string,
  row: NewPropertyInput,
): boolean => {
  const name = row.name.trim();
  return [
    isAvailableClassName(model, name),
    !properties.some((property) => property.name === name),
    name !== localName,
    row.datatype !== 'enum' || row.values.length >= 2,
    row.datatype !== 'object' || Boolean(row.range),
  ].every(Boolean);
};

export const ownPropertyDraft = (row: NewPropertyInput): OwnPropertyDraft => {
  const common = { name: row.name.trim(), isIdentifier: row.isIdentifier };
  if (row.datatype === 'object') {
    return { ...common, kind: 'object', rangeIri: row.range };
  }
  if (row.datatype === 'enum') {
    return { ...common, kind: 'enum', values: row.values };
  }
  return { ...common, kind: 'data', datatype: row.datatype };
};

export const ownPropertyTypeLabel = (property: OwnPropertyDraft): string => {
  if (property.kind === 'data') {
    return property.datatype;
  }
  if (property.kind === 'enum') {
    return property.values.join(', ');
  }
  return property.rangeIri;
};
