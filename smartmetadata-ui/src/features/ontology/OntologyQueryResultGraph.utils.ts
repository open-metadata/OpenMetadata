/**
 * Copyright 2026 SmartMetadata authors.
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

/**
 * Official OntologyQueryResultGraph.utils.ts, ported onto the existing
 * official graph path (OntologyGraphData / OntologyGraphCanvas).
 *
 * Official edges use `from` / `to` and omit `id`. Product G6 already uses
 * `source` / `target` plus a required `id`; this port keeps official
 * triple / label / dedupe behavior and emits the product edge shape so
 * the query-results subgraph can reuse OntologyGraphCanvas. No second
 * G6 stack is introduced.
 */
import type { RelationshipType } from '@/api/relationshipTypes';
import { getTermLexicalValue, type RDFTerm } from '@/api/sparql';
import type {
  OntologyGraphData,
  OntologyGraphEdge,
  OntologyGraphNode,
} from './ontologyGraph';

type QueryBindingRow = Record<string, RDFTerm>;

/** IRIs, not terms: the graph only draws edges between URI-bound variables. */
interface QueryTriple {
  object: string;
  predicate: string;
  subject: string;
}

const SUBJECT_VARIABLES = ['source', 'subject', 's'];
const PREDICATE_VARIABLES = ['predicate', 'relationship', 'p'];
const OBJECT_VARIABLES = ['target', 'object', 'o'];

const URI_TYPE = 'uri';

function findUriBinding(
  row: QueryBindingRow,
  variableNames: string[],
): RDFTerm | undefined {
  const variable = variableNames.find((name) => row[name]?.type === URI_TYPE);

  return variable ? row[variable] : undefined;
}

function toQueryTriple(
  row: QueryBindingRow,
  variables: string[],
): QueryTriple | undefined {
  const namedBindings = {
    object: findUriBinding(row, OBJECT_VARIABLES),
    predicate: findUriBinding(row, PREDICATE_VARIABLES),
    subject: findUriBinding(row, SUBJECT_VARIABLES),
  };
  const uriBindings = variables
    .map((variable) => row[variable])
    .filter((binding): binding is RDFTerm => binding?.type === URI_TYPE);
  const subject = namedBindings.subject ?? uriBindings[0];
  const predicate = namedBindings.predicate ?? uriBindings[1];
  const object = namedBindings.object ?? uriBindings[2];
  let triple: QueryTriple | undefined;

  if (subject && predicate && object) {
    triple = {
      object: getTermLexicalValue(object),
      predicate: getTermLexicalValue(predicate),
      subject: getTermLexicalValue(subject),
    };
  }

  return triple;
}

function decodeUriTail(uri: string): string {
  const tail = uri.split(/[/#]/).filter(Boolean).at(-1) ?? uri;
  let decodedTail = tail;

  try {
    decodedTail = decodeURIComponent(tail);
  } catch {
    decodedTail = tail;
  }

  return decodedTail;
}

function findKnownNode(
  uri: string,
  knownGraph: OntologyGraphData | null,
): OntologyGraphNode | undefined {
  const uriTail = decodeUriTail(uri);

  return knownGraph?.nodes.find(
    (node) =>
      node.id === uriTail ||
      node.fullyQualifiedName === uriTail ||
      uri.endsWith(`/${node.id}`),
  );
}

function toQueryNode(
  uri: string,
  knownGraph: OntologyGraphData | null,
): OntologyGraphNode {
  const knownNode = findKnownNode(uri, knownGraph);

  return {
    ...knownNode,
    id: uri,
    label: knownNode?.originalLabel ?? knownNode?.label ?? decodeUriTail(uri),
    originalLabel: knownNode?.originalLabel ?? knownNode?.label,
    type: knownNode?.type ?? 'glossaryTerm',
  };
}

function getRelationshipLabel(
  predicate: string,
  relationshipTypes: RelationshipType[],
): string {
  const relationshipType = relationshipTypes.find(
    (candidate) => candidate.rdfPredicate === predicate,
  );

  return (
    relationshipType?.displayName ??
    relationshipType?.name ??
    decodeUriTail(predicate)
  );
}

export function buildGraphFromSparqlBindings(
  rows: QueryBindingRow[],
  variables: string[],
  knownGraph: OntologyGraphData | null,
  relationshipTypes: RelationshipType[],
): OntologyGraphData {
  const nodesByUri: Record<string, OntologyGraphNode> = {};
  const edgeKeys = new Set<string>();
  const edges = rows.flatMap((row) => {
    const triple = toQueryTriple(row, variables);
    const rowEdges: OntologyGraphEdge[] = [];

    if (triple) {
      const { object, predicate, subject } = triple;
      const edgeKey = `${subject}\u0000${predicate}\u0000${object}`;
      if (!edgeKeys.has(edgeKey)) {
        edgeKeys.add(edgeKey);
        nodesByUri[subject] = toQueryNode(subject, knownGraph);
        nodesByUri[object] = toQueryNode(object, knownGraph);
        rowEdges.push({
          id: edgeKey,
          label: getRelationshipLabel(predicate, relationshipTypes),
          relationType: predicate,
          source: subject,
          target: object,
        });
      }
    }

    return rowEdges;
  });

  return { edges, nodes: Object.values(nodesByUri) };
}
