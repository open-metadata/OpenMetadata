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
 * With a relation and a direction it returns, by default, the 8 records of the class that
 * relate to the most records along that relation, each with its count. Each record's number
 * counts its joined rows, so a pair that two rows hold counts twice. In either direction
 * the related record must exist, with a whole key, and pass the row filter of its class,
 * which a forward link count does not ask. So the numbers need not add up to `linkCount`.
 * With the measure `linkCount` it returns one number, the links of the relation. A link is
 * a pair of a record of the class that binds the relation and an object key with no null
 * part. The record passes the row filter of its class, and a row of a link table or another
 * contributing table counts only when it passes that table's own row filter. Forward from
 * the binding class the count is every link. The object need not be a record. Inverse from
 * the other class it is the links whose object is a record of the class asked, and the row
 * filter of the object class applies only when the count starts from it.
 */
export interface OntologyAggregateStatementRequest {
    direction?: Direction;
    /**
     * What to count along the relation. Only a request that names a relation and a direction
     * takes one, and a request that names none counts `topRecords`.
     */
    measure?: Measure;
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
 * What to count along the relation. Only a request that names a relation and a direction
 * takes one, and a request that names none counts `topRecords`.
 *
 * What an aggregate over a relation counts. `topRecords` returns the 8 records of the class
 * that relate to the most records along the relation, each with its count. Each record's
 * number counts its joined rows, so a pair that two rows hold counts twice. In either
 * direction the related record must exist, with a whole key, and pass the row filter of its
 * class, which a forward link count does not ask. So the numbers need not add up to
 * `linkCount`. `linkCount` returns one number, the links of the relation. A link is a pair
 * of a record of the class that binds the relation and an object key with no null part. The
 * record passes the row filter of its class, and a row of a link table or another
 * contributing table counts only when it passes that table's own row filter. Forward from
 * the binding class the count is every link. Inverse from the other class it is the links
 * whose object is a record of the start class, and the object need not be a record when the
 * count starts from the binding class. A request that names none asks for `topRecords`.
 */
export enum Measure {
    LinkCount = "linkCount",
    TopRecords = "topRecords",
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
