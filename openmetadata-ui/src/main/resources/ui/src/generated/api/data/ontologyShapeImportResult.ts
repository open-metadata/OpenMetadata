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
 * What a SHACL import wrote, and every construct of the file it did not take over.
 */
export interface OntologyShapeImportResult {
    dryRun:      boolean;
    shapes:      Shape[];
    unsupported: Unsupported[];
}

/**
 * A shape the import wrote, or would write on a dry run.
 */
export interface Shape {
    action:        Action;
    constraintIds: string[];
    name:          string;
}

export enum Action {
    Created = "CREATED",
    Updated = "UPDATED",
}

/**
 * A SHACL construct of the file the shape model does not hold. Reporting it is not an
 * error: the supported parts of the file are imported.
 */
export interface Unsupported {
    /**
     * The construct by name, such as sh:or.
     */
    construct: string;
    message:   string;
    /**
     * Full IRI of the property the construct constrains, when it constrains one.
     */
    path?: string;
    /**
     * Name of the node shape that carries it, when it has one.
     */
    shape?: string;
}
