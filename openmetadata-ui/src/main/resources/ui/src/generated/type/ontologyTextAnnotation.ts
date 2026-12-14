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
 * An RDF text annotation in its source language. An absent language represents a plain
 * string.
 */
export interface OntologyTextAnnotation {
    language?: string;
    predicate: Predicate;
    value:     string;
}

export enum Predicate {
    HTTPWWWW3Org200001RDFSchemaComment = "http://www.w3.org/2000/01/rdf-schema#comment",
    HTTPWWWW3Org200001RDFSchemaLabel = "http://www.w3.org/2000/01/rdf-schema#label",
    HTTPWWWW3Org200402SkosCoreAltLabel = "http://www.w3.org/2004/02/skos/core#altLabel",
    HTTPWWWW3Org200402SkosCoreDefinition = "http://www.w3.org/2004/02/skos/core#definition",
    HTTPWWWW3Org200402SkosCorePrefLabel = "http://www.w3.org/2004/02/skos/core#prefLabel",
}
