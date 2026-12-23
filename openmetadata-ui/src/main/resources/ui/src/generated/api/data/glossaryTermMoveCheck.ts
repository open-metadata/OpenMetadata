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
 * What stops a glossary term from moving to a new parent or glossary, checked without
 * moving it. An empty list of problems means the move is allowed.
 */
export interface GlossaryTermMoveCheck {
    /**
     * The problems found, at most 50.
     */
    problems: MoveProblem[];
    /**
     * How many problems there are in all, which can be more than the list holds.
     */
    total: number;
}

/**
 * One property of one term that blocks the move.
 */
export interface MoveProblem {
    kind: MoveProblemKind;
    /**
     * Name of the property.
     */
    property: string;
    /**
     * Fully qualified name of the term, as it is before the move.
     */
    term: string;
}

/**
 * Why a term in the moved subtree blocks the move. `valueNotCovered`: the term holds a
 * value that no property at the new place accepts, because none declares it or the one that
 * does rejects the value. `nameClash`: a property in the subtree has the same name as one
 * declared at the new place. `requiredValueMissing`: a property declared at the new place
 * is required and the term holds no value for it.
 */
export enum MoveProblemKind {
    NameClash = "nameClash",
    RequiredValueMissing = "requiredValueMissing",
    ValueNotCovered = "valueNotCovered",
}
