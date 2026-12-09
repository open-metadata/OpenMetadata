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
/**
 * For each candidate operation, whether a declined definition matches its type, IRI and
 * content digest. Results come in the order of the candidates.
 */
export interface OntologyDeclinedDefinitionMatches {
    matches: Match[];
}

export interface Match {
    declined: boolean;
    /**
     * Absent for an operation that carries no definition.
     */
    iri?:          string;
    operationId:   string;
    operationType: OperationType;
    /**
     * The digest the server computed for the candidate. Absent for an operation that carries no
     * definition.
     */
    payloadDigest?: string;
    /**
     * The matching record, present exactly when declined is true.
     */
    record?: OntologyDeclinedDefinition;
}

export enum OperationType {
    AddRelationship = "ADD_RELATIONSHIP",
    CreateGlossary = "CREATE_GLOSSARY",
    CreateTerm = "CREATE_TERM",
    DeleteAxiom = "DELETE_AXIOM",
    DeleteConcept = "DELETE_CONCEPT",
    DeleteMapping = "DELETE_MAPPING",
    DeleteProperty = "DELETE_PROPERTY",
    DeleteRelationship = "DELETE_RELATIONSHIP",
    DeleteTerm = "DELETE_TERM",
    UpdateRelationship = "UPDATE_RELATIONSHIP",
    UpdateTerm = "UPDATE_TERM",
    UpsertAxiom = "UPSERT_AXIOM",
    UpsertBinding = "UPSERT_BINDING",
    UpsertConcept = "UPSERT_CONCEPT",
    UpsertMapping = "UPSERT_MAPPING",
    UpsertProperty = "UPSERT_PROPERTY",
    UpsertShape = "UPSERT_SHAPE",
}

/**
 * The matching record, present exactly when declined is true.
 *
 * A definition that a person declined to add to an ontology. The record is keyed by the
 * operation type, the definition's IRI and the digest of its content, so a definition that
 * changes is no longer declined.
 */
export interface OntologyDeclinedDefinition {
    /**
     * The change set the declined operation came from.
     */
    changeSetId: string;
    declinedAt:  number;
    declinedBy:  string;
    /**
     * The definition's IRI. An axiom has none of its own, so it carries its subject IRI.
     */
    iri:        string;
    ontologyId: string;
    /**
     * The declined operation's id in that change set.
     */
    operationId:   string;
    operationType: OperationType;
    /**
     * Lower-case hexadecimal SHA-256 of the definition's canonical JSON, without id, version,
     * updatedAt, updatedBy, href and changeDescription. Only the server computes it.
     */
    payloadDigest: string;
    reason?:       string;
}
