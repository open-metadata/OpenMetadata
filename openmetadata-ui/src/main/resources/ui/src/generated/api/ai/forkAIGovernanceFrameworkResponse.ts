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
 * Response returned after forking an AI Governance Framework.
 */
export interface ForkAIGovernanceFrameworkResponse {
    /**
     * Summaries of controls copied into the forked framework.
     */
    copiedControls: CopiedAIFrameworkControl[];
    /**
     * Number of controls copied into the forked framework.
     */
    copiedControlsCount: number;
    /**
     * The newly-created forked framework.
     */
    framework: AIGovernanceFramework;
}

/**
 * Summary of a framework control copied into the forked framework.
 */
export interface CopiedAIFrameworkControl {
    /**
     * Stable short code for the copied control.
     */
    code?: string;
    name?: string;
}

/**
 * The newly-created forked framework.
 *
 * Workspace-level AI governance framework configuration. A framework is a library of
 * controls that drives compliance assessments. Enabling a framework auto-applies it to
 * in-scope AI assets via the autoApply rules.
 */
export interface AIGovernanceFramework {
    assessmentCadence?: AssessmentCadence;
    autoApply?:         AutoApplyRules;
    /**
     * Change that led to this version
     */
    changeDescription?: ChangeDescription;
    /**
     * Links this framework entity to the closed ComplianceFramework enum stored on each
     * aiCompliance.complianceRecords[] entry of an AI asset. The coverage / readiness joins
     * match asset records back to this framework by this enum rather than by the free-form
     * entity name, so frameworks whose name does not equal an enum value (e.g. seeded
     * singapore_mgf, china_ai, us_bill_of_rights, soc2_ai, or any fork) still attribute their
     * records correctly. When unset, built-in seed frameworks are resolved from their name via
     * a known alias map, and any other name is matched case-insensitively against the enum
     * values for backward compatibility.
     */
    complianceFramework?: ComplianceFramework;
    /**
     * When true, indicates the entity has been soft deleted
     */
    deleted?: boolean;
    /**
     * Description of what this framework covers.
     */
    description?: string;
    /**
     * Display name (e.g. 'EU AI Act').
     */
    displayName?: string;
    /**
     * Domains this framework belongs to
     */
    domains?: EntityReference[];
    /**
     * Whether this framework is enabled in the workspace. Disabled frameworks remain in the
     * library but do not auto-apply.
     */
    enabled?: boolean;
    /**
     * Entity extension data with custom attributes
     */
    extension?: any;
    /**
     * When source is 'ForkedFrom', the framework this was forked from.
     */
    forkedFrom?: EntityReference;
    /**
     * Fully qualified name of the framework.
     */
    fullyQualifiedName?: string;
    /**
     * Link to this resource
     */
    href?: string;
    /**
     * Unique identifier of the AI Governance Framework.
     */
    id: string;
    /**
     * Change that led to this version
     */
    incrementalChangeDescription?: ChangeDescription;
    lifeCycle?:                    LifeCycle;
    /**
     * Name that identifies this framework (e.g. eu_ai_act).
     */
    name: string;
    /**
     * Next certification or assessment deadline.
     */
    nextDeadline?: number;
    /**
     * Owners of this framework configuration.
     */
    owners?: EntityReference[];
    /**
     * External reference for the framework (e.g. 'Reg EU 2024/1689', 'AI 100-1', 'ISO/IEC
     * 42001:2023').
     */
    reference?: string;
    /**
     * Geographic jurisdiction this framework covers (e.g. 'European Union', 'United States',
     * 'Global').
     */
    region?:     string;
    source?:     FrameworkSource;
    sourceHash?: string;
    /**
     * Users or teams responsible for this framework's assessments.
     */
    stewards?: EntityReference[];
    /**
     * Tags for this framework.
     */
    tags?: TagLabel[];
    /**
     * Last update time in Unix epoch milliseconds
     */
    updatedAt?: number;
    /**
     * User who made the update
     */
    updatedBy?: string;
    /**
     * Metadata version of the entity
     */
    version?: number;
}

/**
 * How often this framework requires reassessment of in-scope assets
 */
export enum AssessmentCadence {
    Annual = "Annual",
    Monthly = "Monthly",
    Quarterly = "Quarterly",
    SemiAnnual = "SemiAnnual",
}

/**
 * Predicate that determines which AI assets this framework automatically applies to. An
 * asset is in-scope when its attributes match every populated rule (empty list = match any).
 */
export interface AutoApplyRules {
    /**
     * AI asset types this framework applies to (aiApplication, llmModel, mcpServer)
     */
    assetTypes?: string[];
    /**
     * Deployment stages this framework applies to (Production, Staging, Development, etc.)
     */
    deploymentStages?: string[];
    /**
     * Deployment regions this framework applies to (EU, US, UK, APAC, CA, LATAM, MENA)
     */
    regions?: string[];
    /**
     * Risk classifications this framework applies to (Unacceptable, High, Limited, Minimal)
     */
    riskClasses?: string[];
}

/**
 * Change that led to this version
 *
 * Description of the change.
 */
export interface ChangeDescription {
    changeSummary?: { [key: string]: ChangeSummary };
    /**
     * Names of fields added during the version changes.
     */
    fieldsAdded?: FieldChange[];
    /**
     * Fields deleted during the version changes with old value before deleted.
     */
    fieldsDeleted?: FieldChange[];
    /**
     * Fields modified during the version changes with old and new values.
     */
    fieldsUpdated?: FieldChange[];
    /**
     * When a change did not result in change, this could be same as the current version.
     */
    previousVersion?: number;
}

export interface ChangeSummary {
    changedAt?: number;
    /**
     * Name of the user or bot who made this change
     */
    changedBy?:    string;
    changeSource?: ChangeSource;
    [property: string]: any;
}

/**
 * The source of the change. This will change based on the context of the change (example:
 * manual vs programmatic)
 */
export enum ChangeSource {
    Automated = "Automated",
    Derived = "Derived",
    Ingested = "Ingested",
    Manual = "Manual",
    Propagated = "Propagated",
    Suggested = "Suggested",
}

export interface FieldChange {
    /**
     * Name of the entity field that changed.
     */
    name?: string;
    /**
     * New value of the field. Note that this is a JSON string and use the corresponding field
     * type to deserialize it.
     */
    newValue?: any;
    /**
     * Previous value of the field. Note that this is a JSON string and use the corresponding
     * field type to deserialize it.
     */
    oldValue?: any;
}

/**
 * Links this framework entity to the closed ComplianceFramework enum stored on each
 * aiCompliance.complianceRecords[] entry of an AI asset. The coverage / readiness joins
 * match asset records back to this framework by this enum rather than by the free-form
 * entity name, so frameworks whose name does not equal an enum value (e.g. seeded
 * singapore_mgf, china_ai, us_bill_of_rights, soc2_ai, or any fork) still attribute their
 * records correctly. When unset, built-in seed frameworks are resolved from their name via
 * a known alias map, and any other name is matched case-insensitively against the enum
 * values for backward compatibility.
 *
 * Type of AI compliance framework
 */
export enum ComplianceFramework {
    CanadaAIDA = "Canada_AIDA",
    ChinaAIRegulations = "China_AI_Regulations",
    Custom = "Custom",
    EUAIAct = "EU_AI_Act",
    ISOIEC42001 = "ISO_IEC_42001",
    NISTAIRmf = "NIST_AI_RMF",
    SingaporeModelAIGovernance = "Singapore_Model_AI_Governance",
    Soc2_AI = "SOC_2_AI",
    UKAIRegulation = "UK_AI_Regulation",
    USAIBillOfRights = "US_AI_Bill_of_Rights",
}

/**
 * Domains this framework belongs to
 *
 * This schema defines the EntityReferenceList type used for referencing an entity.
 * EntityReference is used for capturing relationships from one entity to another. For
 * example, a table has an attribute called database of type EntityReference that captures
 * the relationship of a table `belongs to a` database.
 *
 * This schema defines the EntityReference type used for referencing an entity.
 * EntityReference is used for capturing relationships from one entity to another. For
 * example, a table has an attribute called database of type EntityReference that captures
 * the relationship of a table `belongs to a` database.
 *
 * When source is 'ForkedFrom', the framework this was forked from.
 *
 * User, Pipeline, Query that created,updated or accessed the data asset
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
 * This schema defines Life Cycle Properties.
 */
export interface LifeCycle {
    /**
     * Access Details about accessed aspect of the data asset
     */
    accessed?: AccessDetails;
    /**
     * Access Details about created aspect of the data asset
     */
    created?: AccessDetails;
    /**
     * Access Details about updated aspect of the data asset
     */
    updated?: AccessDetails;
}

/**
 * Access Details about accessed aspect of the data asset
 *
 * Access details of an entity
 *
 * Access Details about created aspect of the data asset
 *
 * Access Details about updated aspect of the data asset
 */
export interface AccessDetails {
    /**
     * User, Pipeline, Query that created,updated or accessed the data asset
     */
    accessedBy?: EntityReference;
    /**
     * Any process that accessed the data asset that is not captured in OpenMetadata.
     */
    accessedByAProcess?: string;
    /**
     * Timestamp of data asset accessed for creation, update, read.
     */
    timestamp: number;
}

/**
 * Where the framework definition came from
 */
export enum FrameworkSource {
    BuiltIn = "BuiltIn",
    Custom = "Custom",
    ForkedFrom = "ForkedFrom",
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
