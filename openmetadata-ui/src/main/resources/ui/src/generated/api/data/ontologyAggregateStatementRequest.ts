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
 * Asks for a counting statement. Without a relation it counts the records of the class.
 * With a relation and a direction it returns the 8 records of the class that relate to the
 * most records along that relation, each with its count.
 */
export interface OntologyAggregateStatementRequest {
    direction?: Direction;
    /**
     * Id of the class at the far end of the relation. Leave it out when the relation names one
     * class on that side, its range for `forward` and its domain for `inverse`.
     */
    relatedClass?: string;
    /**
     * Id of the object property to follow.
     */
    relation?: string;
    version?:  Version;
}

/**
 * Which way a statement follows a relation. `forward` goes from a record of the class that
 * binds the relation to the records it names. `inverse` goes from a named record back to
 * the records that name it.
 */
export enum Direction {
    Forward = "forward",
    Inverse = "inverse",
}

/**
 * Which version of the ontology a statement reads. `release` is the active release. `draft`
 * is the working draft, and reading it takes `EditAll` on the ontology. The class, its
 * properties, the display name flag and the relations come from that version. Bindings sit
 * outside versions and are always current.
 */
export enum Version {
    Draft = "draft",
    Release = "release",
}
