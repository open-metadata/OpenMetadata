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
 * Payload for Suggestion tasks.
 */
export interface SuggestionPayload {
    /**
     * Confidence score for AI-generated suggestions (0-100).
     */
    confidence?: number;
    /**
     * Current value of the field.
     */
    currentValue?: string;
    /**
     * Path to the property being updated. For a Description or Tag suggestion it is written as
     * <container>.<name>[.<child name>...].<description|tags>, for example
     * 'columns.customer_id.description', or 'description' / 'tags' alone for the entity itself.
     * A TableConstraint suggestion's path is 'tableConstraints'. A TestCase suggestion's path
     * is 'testCases'.
     */
    fieldPath: string;
    /**
     * Explanation of why this suggestion was made.
     */
    reasoning?: string;
    /**
     * Source of the suggestion.
     */
    source?: Source;
    /**
     * Suggested new value for the field. For a TableConstraint suggestion it is one
     * tableConstraint object written as JSON: its constraintType (PRIMARY_KEY, UNIQUE or
     * FOREIGN_KEY), its columns, and for a foreign key its referredColumns as full column names
     * and its relationshipType. For a TestCase suggestion it is a testCaseProposal written as
     * JSON: the test case to create, with the statement that lists the records it counts and
     * where it comes from.
     */
    suggestedValue: string;
    /**
     * Type of suggestion.
     */
    suggestionType: SuggestionType;
}

/**
 * Source of the suggestion.
 */
export enum Source {
    Agent = "Agent",
    AutoPilot = "AutoPilot",
    Ingestion = "Ingestion",
    User = "User",
}

/**
 * Type of suggestion.
 */
export enum SuggestionType {
    CustomProperty = "CustomProperty",
    Description = "Description",
    Domain = "Domain",
    Owner = "Owner",
    TableConstraint = "TableConstraint",
    Tag = "Tag",
    TestCase = "TestCase",
    Tier = "Tier",
}
