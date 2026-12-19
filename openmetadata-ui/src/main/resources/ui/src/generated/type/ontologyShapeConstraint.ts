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
 * One constraint of an ontology shape: the values a property may take on instances of the
 * shape's target class.
 */
export interface OntologyShapeConstraint {
    /**
     * Every value must be an instance of this class.
     */
    classIri?: string;
    /**
     * Every value must be a literal of this datatype.
     */
    datatypeIri?: string;
    /**
     * Identity of the constraint inside its shape. It stays the same when the constraint is
     * edited.
     */
    id: string;
    /**
     * Every value must be one of these nodes.
     */
    in?:           Value[];
    maxCount?:     number;
    maxInclusive?: Literal;
    minCount?:     number;
    minInclusive?: Literal;
    /**
     * Full IRI of the ontology property the constraint applies to.
     */
    path: string;
    /**
     * Every value's lexical form must match this regular expression.
     */
    pattern?: string;
}

/**
 * A node a constraint accepts: an IRI or a literal, never both.
 */
export interface Value {
    iri?:     string;
    literal?: Literal;
}

/**
 * A typed OWL literal.
 */
export interface Literal {
    datatypeIri?: string;
    value:        string;
}
