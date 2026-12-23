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
 * The suggested value of a TestCase suggestion: the test case to create, the statement that
 * lists the records it counts, and where it comes from. Approving the suggestion creates
 * the test case with those values and nothing else.
 */
export interface TestCaseProposal {
    /**
     * Where the test comes from. It carries the identity of the check, the table bindings it
     * was built from and the digest of its content.
     */
    generatedBy: GeneratedBy;
    /**
     * The statement that lists the keys of the records the test counts, for a person to read.
     * It is stored on the test case as it is, and no test runner executes it.
     */
    inspectionQuery: string;
    /**
     * The test case to create, in the shape a request to create a test case takes.
     */
    testCase: CreateTestCaseRequest;
}

/**
 * Where the test comes from. It carries the identity of the check, the table bindings it
 * was built from and the digest of its content.
 *
 * Where a generated test comes from: the part of a shape constraint it checks on one table.
 * Only a suggestion that creates the test and the server's own reconcile set it, and the
 * test definition, the entity link and the parameter values of such a test cannot be edited.
 */
export interface GeneratedBy {
    /**
     * The class whose records the test counts violations of.
     */
    class: EntityReference;
    /**
     * Id of the constraint within its shape.
     */
    constraintId: string;
    /**
     * Lowercase hex SHA-256 of the canonical JSON of the test definition, the entity link and
     * the parameter values.
     */
    contentDigest: string;
    /**
     * Lowercase hex SHA-256 that names the check. It holds no test definition and no value of
     * the constraint, so a changed bound keeps it.
     */
    identity: string;
    /**
     * The part of the constraint the test checks: minCount, maxCount, class, datatype, range,
     * in or pattern.
     */
    part: string;
    /**
     * Every table binding the statement was built from.
     */
    readBindings: GeneratedByBinding[];
    /**
     * The shape whose constraint the test checks.
     */
    shape: EntityReference;
}

/**
 * The class whose records the test counts violations of.
 *
 * This schema defines the EntityReference type used for referencing an entity.
 * EntityReference is used for capturing relationships from one entity to another. For
 * example, a table has an attribute called database of type EntityReference that captures
 * the relationship of a table `belongs to a` database.
 *
 * The shape whose constraint the test checks.
 *
 * Owners of this test
 *
 * This schema defines the EntityReferenceList type used for referencing an entity.
 * EntityReference is used for capturing relationships from one entity to another. For
 * example, a table has an attribute called database of type EntityReference that captures
 * the relationship of a table `belongs to a` database.
 */
export interface EntityReference {
    /**
     * If true the entity referred to has been soft-deleted.
     */
    deleted?: boolean;
    /**
     * Optional description of entity.
     */
    description?: string;
    /**
     * Display Name that identifies this entity.
     */
    displayName?: string;
    /**
     * Fully qualified name of the entity instance. For entities such as tables, databases
     * fullyQualifiedName is returned in this field. For entities that don't have name hierarchy
     * such as `user` and `team` this will be same as the `name` field.
     */
    fullyQualifiedName?: string;
    /**
     * Link to the entity resource.
     */
    href?: string;
    /**
     * Unique identifier that identifies an entity instance.
     */
    id: string;
    /**
     * If true the relationship indicated by this entity reference is inherited from the parent
     * entity.
     */
    inherited?: boolean;
    /**
     * Name of the entity instance.
     */
    name?: string;
    /**
     * Entity type/class name - Examples: `database`, `table`, `metrics`, `databaseService`,
     * `dashboardService`...
     */
    type: string;
}

/**
 * One table binding that the statement of a generated test was built from, with the binding
 * revision of its class.
 */
export interface GeneratedByBinding {
    /**
     * Id of the bound table.
     */
    assetId: string;
    /**
     * Id of the class that binds the table.
     */
    conceptId: string;
    /**
     * Revision of the bindings of the class when the test was generated.
     */
    revision: number;
}

/**
 * The test case to create, in the shape a request to create a test case takes.
 *
 * Test is a test definition to capture data quality tests.
 */
export interface CreateTestCaseRequest {
    /**
     * Compute the passed and failed row count for the test case.
     */
    computePassedFailedRowCount?: boolean;
    /**
     * Name of the data quality dimension this test case belongs to. When not set, it defaults
     * to the dimension of the test definition. Any dimension registered in Settings >
     * Preferences > Data Quality can be used, system and custom alike.
     */
    dataQualityDimension?: string;
    /**
     * Description of the testcase.
     */
    description?: string;
    /**
     * List of columns to group test results by dimensions. When specified, the test will be
     * executed both overall and grouped by these columns to provide fine-grained data quality
     * insights.
     */
    dimensionColumns?: string[];
    /**
     * Display Name that identifies this test.
     */
    displayName?: string;
    entityLink:   string;
    /**
     * Name that identifies this test case.
     */
    name: string;
    /**
     * Owners of this test
     */
    owners?:          EntityReference[];
    parameterValues?: TestCaseParameterValue[];
    /**
     * Reviewers of this test
     */
    reviewers?: EntityReference[];
    /**
     * Tags for this test case. This is an inherited field from the parent entity and is not set
     * directly on the test case.
     */
    tags?: TagLabel[];
    /**
     * Fully qualified name of the test definition.
     */
    testDefinition: string;
    /**
     * Number of top dimension values to show before grouping the rest as Others. Controls the
     * cardinality of dimensional test results. Defaults to 5 when not specified.
     */
    topDimensions?: number;
    /**
     * If the test definition supports it, use dynamic assertion to evaluate the test case.
     */
    useDynamicAssertion?: boolean;
}

/**
 * This schema defines the parameter values that can be passed for a Test Case.
 */
export interface TestCaseParameterValue {
    /**
     * name of the parameter. Must match the parameter names in testCaseParameterDefinition
     */
    name?: string;
    /**
     * value to be passed for the Parameters. These are input from Users. We capture this in
     * string and convert during the runtime.
     */
    value?: string;
    [property: string]: any;
}

/**
 * This schema defines the type for labeling an entity with a Tag.
 */
export interface TagLabel {
    /**
     * Timestamp when this tag was applied in ISO 8601 format
     */
    appliedAt?: Date;
    /**
     * Who it is that applied this tag (e.g: a bot, AI or a human)
     */
    appliedBy?: string;
    /**
     * Description for the tag label.
     */
    description?: string;
    /**
     * Display Name that identifies this tag.
     */
    displayName?: string;
    /**
     * Link to the tag resource.
     */
    href?: string;
    /**
     * Label type describes how a tag label was applied. 'Manual' indicates the tag label was
     * applied by a person. 'Derived' indicates a tag label was derived using the associated tag
     * relationship (see Classification.json for more details). 'Propagated` indicates a tag
     * label was propagated from upstream based on lineage. 'Automated' is used when a tool was
     * used to determine the tag label.
     */
    labelType: LabelType;
    /**
     * Additional metadata associated with this tag label, such as recognizer information for
     * automatically applied tags.
     */
    metadata?: TagLabelMetadata;
    /**
     * Name of the tag or glossary term.
     */
    name?: string;
    /**
     * An explanation of why this tag was proposed, specially for autoclassification tags
     */
    reason?: string;
    /**
     * Label is from Tags or Glossary.
     */
    source: TagSource;
    /**
     * 'Suggested' state is used when a tag label is suggested by users or tools. Owner of the
     * entity must confirm the suggested labels before it is marked as 'Confirmed'.
     */
    state:  State;
    style?: Style;
    tagFQN: string;
}

/**
 * Label type describes how a tag label was applied. 'Manual' indicates the tag label was
 * applied by a person. 'Derived' indicates a tag label was derived using the associated tag
 * relationship (see Classification.json for more details). 'Propagated` indicates a tag
 * label was propagated from upstream based on lineage. 'Automated' is used when a tool was
 * used to determine the tag label.
 */
export enum LabelType {
    Automated = "Automated",
    Derived = "Derived",
    Generated = "Generated",
    Manual = "Manual",
    Propagated = "Propagated",
}

/**
 * Additional metadata associated with this tag label, such as recognizer information for
 * automatically applied tags.
 *
 * Additional metadata associated with a tag label, including information about how the tag
 * was applied.
 */
export interface TagLabelMetadata {
    /**
     * Epoch time in milliseconds when the certification tag expires
     */
    expiryDate?: number;
    /**
     * Metadata about the recognizer that automatically applied this tag
     */
    recognizer?: TagLabelRecognizerMetadata;
}

/**
 * Metadata about the recognizer that automatically applied this tag
 *
 * Metadata about the recognizer that applied a tag, including scoring and pattern
 * information.
 */
export interface TagLabelRecognizerMetadata {
    /**
     * Details of patterns that matched during recognition
     */
    patterns?: PatternMatch[];
    /**
     * Unique identifier of the recognizer that applied this tag
     */
    recognizerId: string;
    /**
     * Human-readable name of the recognizer
     */
    recognizerName: string;
    /**
     * Confidence score assigned by the recognizer (0.0 to 1.0)
     */
    score: number;
    /**
     * What the recognizer analyzed to apply this tag
     */
    target?: Target;
}

/**
 * Information about a pattern that matched during recognition
 */
export interface PatternMatch {
    /**
     * Name of the pattern that matched
     */
    name: string;
    /**
     * Regular expression or pattern definition
     */
    regex?: string;
    /**
     * Confidence score for this specific pattern match
     */
    score: number;
}

/**
 * What the recognizer analyzed to apply this tag
 */
export enum Target {
    ColumnName = "column_name",
    Content = "content",
}

/**
 * Label is from Tags or Glossary.
 */
export enum TagSource {
    Classification = "Classification",
    Glossary = "Glossary",
}

/**
 * 'Suggested' state is used when a tag label is suggested by users or tools. Owner of the
 * entity must confirm the suggested labels before it is marked as 'Confirmed'.
 */
export enum State {
    Confirmed = "Confirmed",
    Suggested = "Suggested",
}

/**
 * UI Style is used to associate a color code and/or icon to entity to customize the look of
 * that entity in UI.
 */
export interface Style {
    /**
     * Hex Color Code to mark an entity such as GlossaryTerm, Tag, Domain or Data Product.
     */
    color?: string;
    /**
     * Cover image configuration for the entity.
     */
    coverImage?: CoverImage;
    /**
     * An icon to associate with GlossaryTerm, Tag, Domain or Data Product.
     */
    iconURL?: string;
}

/**
 * Cover image configuration for the entity.
 *
 * Cover image configuration for an entity. This is used to display a banner or header image
 * for entities like Domain, Glossary, Data Product, etc.
 */
export interface CoverImage {
    /**
     * Position of the cover image in CSS background-position format. Supports keywords (top,
     * center, bottom) or pixel values (e.g., '20px 30px').
     */
    position?: string;
    /**
     * URL of the cover image.
     */
    url?: string;
}
