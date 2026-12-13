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
 * Asks for the statement that lists records of a class: the key, the display name and the
 * bound columns of its identity table, at most 25 rows.
 */
export interface OntologyFindStatementRequest {
    /**
     * Columns and tables the statement must not return. Leave it out to return every column.
     */
    mask?: Mask;
    /**
     * Text to look for in the display name. Empty text matches every record. Text with no
     * uppercase letter matches without regard to case. Text with an uppercase letter is
     * compared as the engine compares the column. It takes at most 256 characters and no
     * control character. A class that binds no display name column on its identity table takes
     * no match text.
     */
    matchText?: string;
    version?:   Version;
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
