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
 * Asks for the statement that lists the records one record relates to along one relation.
 * The statement asks for 26 rows, and the 26th says only that more exist. It orders the
 * related records by their key, so a client reads the next page by sending the key of the
 * last related record it holds as `after`. The engine compares and orders with its own
 * collation, so a client must not merge pages that came from two connections.
 */
export interface OntologyExpandStatementRequest {
    /**
     * The key of the last related record the client holds, in the key order of the related
     * class, typed as `key` is: one value for each column of the related key, each parsed as
     * the data type of its column. The statement then returns the related records whose key
     * comes after it. Leave it out, or send an empty list, to start at the first related
     * record. A value of the wrong type for its column, or a number of values other than the
     * key has, is a 400. Two keys that the engine's collation holds equal compare as one key,
     * such as `x` and `X` under MySQL's default collation, so a page that ends on one of them
     * starts after both and the other is skipped.
     */
    after?:    any[];
    direction: Direction;
    key:       any[];
    /**
     * Columns and tables the statement must not return. Leave it out to return every column.
     */
    mask?: Mask;
    /**
     * Id of the class at the far end of the relation. Leave it out when the relation names one
     * class on that side, its range for `forward` and its domain for `inverse`.
     */
    relatedClass?: string;
    /**
     * Id of the object property to follow.
     */
    relation: string;
    version?: Version;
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
 * Columns and tables the statement must not return. Leave it out to return every column.
 *
 * Columns and tables whose values a statement must not return. A masked column that is not
 * a key column is written as `NULL AS <name>`. A masked column is still used to join,
 * filter and order, and a key column is still returned, flagged `masked` in the plan. A
 * request that sets match text against a masked display name column is a 400, because the
 * match would reveal the values. See
 * ADR:2026-12-08-statement-masks-withhold-columns-from-the-select-list.
 */
export interface Mask {
    /**
     * Columns withheld from tables that are otherwise returned.
     */
    columns?: MaskedColumns[];
    /**
     * Ids of tables withheld whole: every column of the table that is not part of a key.
     */
    tables?: string[];
}

/**
 * Columns of one table that a statement withholds.
 */
export interface MaskedColumns {
    /**
     * Names of the columns, as the table holds them. A nested column is named by its dotted
     * path, and naming a top-level column withholds every column below it.
     */
    names: string[];
    /**
     * Id of the table.
     */
    table: string;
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
