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
 * Which version of the ontology a statement reads. `release` is the active release. `draft`
 * is the working draft, and reading it takes `EditAll` on the ontology. The class, its
 * properties, the display name flag and the relations come from that version. Bindings sit
 * outside versions and are always current.
 */
export enum Version {
    Draft = "draft",
    Release = "release",
}
