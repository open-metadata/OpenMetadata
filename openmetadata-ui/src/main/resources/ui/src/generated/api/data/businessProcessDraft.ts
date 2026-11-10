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
 * The working draft of a business process: what the designer loads, and what saving the
 * draft returns.
 */
export interface BusinessProcessDraft {
    draft: DraftSummary;
    /**
     * Validation issues of the draft, errors first.
     */
    issues:            Issue[];
    publicationStatus: PublicationStatus;
    /**
     * The draft document. Present when the draft is read, absent in the response to a save.
     */
    xml?: string;
}

/**
 * The working draft that the designer saves. Its content is read through GET .../draft,
 * which needs EditAll.
 */
export interface DraftSummary {
    /**
     * True when links changed since the last publish.
     */
    linksChanged?: boolean;
    /**
     * Counts the changes to the draft's links. Every link edit that changes a link adds one,
     * and nothing resets it, so a publish can name the links its caller saw.
     */
    linksRevision?: number;
    /**
     * When the draft was last saved.
     */
    savedAt: number;
    /**
     * User who last saved the draft.
     */
    savedBy: string;
    /**
     * Lowercase hex SHA-256 of the draft bytes. It is the draft's strong ETag.
     */
    sha256: string;
    /**
     * Size of the draft in bytes.
     */
    sizeBytes: number;
    /**
     * Events, activities and gateways in the draft.
     */
    stepCount?: number;
}

/**
 * A validation finding on the draft. Errors block publishing; warnings do not.
 */
export interface Issue {
    /**
     * What is wrong. noStartEvent and noIncomingFlow are errors; the others are warnings.
     */
    code: Code;
    /**
     * Id of the BPMN element the issue is about. Absent when the issue is about the whole
     * diagram.
     */
    elementId?: string;
    /**
     * English description for API clients. The UI words each issue from its code and element.
     */
    message:  string;
    severity: Severity;
}

/**
 * What is wrong. noStartEvent and noIncomingFlow are errors; the others are warnings.
 */
export enum Code {
    DanglingLink = "danglingLink",
    DeletedAsset = "deletedAsset",
    MissingCondition = "missingCondition",
    NoEndEvent = "noEndEvent",
    NoIncomingFlow = "noIncomingFlow",
    NoOutgoingFlow = "noOutgoingFlow",
    NoStartEvent = "noStartEvent",
}

export enum Severity {
    Error = "error",
    Warning = "warning",
}

/**
 * Publication state derived by the server from the published document and the working
 * draft. Draft: never published. Published: the draft equals the published document and
 * links did not change. UnpublishedChanges: otherwise. Not stored, and clients cannot set
 * it.
 */
export enum PublicationStatus {
    Draft = "Draft",
    Published = "Published",
    UnpublishedChanges = "UnpublishedChanges",
}
