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
export interface AccessEvaluation {
    results: AccessResult[];
}

export interface AccessResult {
    check:          AccessCheck;
    members:        AccessMember[];
    membersChecked: number;
    membersTotal:   number;
    principal:      AccessPrincipal;
    saved:          AccessDecision;
    withDraft?:     AccessDecision;
}

export interface AccessCheck {
    assetFqn?: string;
    operation: Operation;
    resource:  string;
    whatIf?:   AccessWhatIf;
}

/**
 * This schema defines all possible operations on metadata of entities in OpenMetadata.
 */
export enum Operation {
    All = "All",
    AuditLogs = "AuditLogs",
    BulkCreate = "BulkCreate",
    BulkUpdate = "BulkUpdate",
    CloseTask = "CloseTask",
    CollaborateAll = "CollaborateAll",
    Comment = "Comment",
    Create = "Create",
    CreateIngestionPipelineAutomator = "CreateIngestionPipelineAutomator",
    CreateProperty = "CreateProperty",
    CreateScim = "CreateScim",
    CreateTask = "CreateTask",
    CreateTests = "CreateTests",
    Delete = "Delete",
    DeleteProperty = "DeleteProperty",
    DeleteScim = "DeleteScim",
    DeleteTestCaseFailedRowsSample = "DeleteTestCaseFailedRowsSample",
    Deploy = "Deploy",
    EditAll = "EditAll",
    EditCertification = "EditCertification",
    EditCustomFields = "EditCustomFields",
    EditDataProfile = "EditDataProfile",
    EditDescription = "EditDescription",
    EditDisplayName = "EditDisplayName",
    EditDomains = "EditDomains",
    EditEntityRelationship = "EditEntityRelationship",
    EditGlossaryTerms = "EditGlossaryTerms",
    EditIngestionPipelineStatus = "EditIngestionPipelineStatus",
    EditKnowledgePanel = "EditKnowledgePanel",
    EditLifeCycle = "EditLifeCycle",
    EditLineage = "EditLineage",
    EditOwners = "EditOwners",
    EditPage = "EditPage",
    EditPolicy = "EditPolicy",
    EditProperty = "EditProperty",
    EditPropertyValues = "EditPropertyValues",
    EditQueries = "EditQueries",
    EditReviewers = "EditReviewers",
    EditRole = "EditRole",
    EditSampleData = "EditSampleData",
    EditScim = "EditScim",
    EditStatus = "EditStatus",
    EditTags = "EditTags",
    EditTask = "EditTask",
    EditTeams = "EditTeams",
    EditTestDefinitionLibrary = "EditTestDefinitionLibrary",
    EditTests = "EditTests",
    EditTier = "EditTier",
    EditUsage = "EditUsage",
    EditUserNotificationTemplate = "EditUserNotificationTemplate",
    EditUsers = "EditUsers",
    ExecuteSparqlQuery = "ExecuteSparqlQuery",
    GenerateToken = "GenerateToken",
    Impersonate = "Impersonate",
    Kill = "Kill",
    ReassignTask = "ReassignTask",
    ResolveTask = "ResolveTask",
    Suggest = "Suggest",
    Trigger = "Trigger",
    ViewAll = "ViewAll",
    ViewBasic = "ViewBasic",
    ViewCustomFields = "ViewCustomFields",
    ViewDataProfile = "ViewDataProfile",
    ViewProfilerGlobalConfiguration = "ViewProfilerGlobalConfiguration",
    ViewQueries = "ViewQueries",
    ViewSampleData = "ViewSampleData",
    ViewScim = "ViewScim",
    ViewTestCaseFailedRowsSample = "ViewTestCaseFailedRowsSample",
    ViewTestDefinitionLibrary = "ViewTestDefinitionLibrary",
    ViewTests = "ViewTests",
    ViewUsage = "ViewUsage",
}

export interface AccessWhatIf {
    domains?: string[];
    owners?:  AccessPrincipal[];
    tags?:    string[];
}

export interface AccessPrincipal {
    name: string;
    type: Type;
}

export enum Type {
    Team = "team",
    User = "user",
}

export interface AccessMember {
    principal:  AccessPrincipal;
    saved:      AccessDecision;
    withDraft?: AccessDecision;
}

export interface AccessDecision {
    decidedBy?: AccessSource;
    decision:   Decision;
    overruled?: AccessSource[];
    reason:     Reason;
    steps?:     AccessStep[];
}

export interface AccessSource {
    /**
     * The actual owning team on an owner-only deny path. Absent on membership paths.
     */
    ownerTeam?: string;
    /**
     * From the granting or denying team down to the principal. Direct roles use the user alone.
     * Owner-only paths end at the asset owner.
     */
    path:   string[];
    policy: string;
    role?:  string;
    rule:   string;
}

export enum Decision {
    Allow = "Allow",
    Conditional = "Conditional",
    Deny = "Deny",
}

export enum Reason {
    Admin = "Admin",
    NoRule = "NoRule",
    Reviewer = "Reviewer",
    Rule = "Rule",
}

export interface AccessStep {
    condition?: string;
    /**
     * The expression result when evaluated. Absent for unconditional, out-of-scope or deferred
     * rules.
     */
    conditionResult?: boolean;
    effect:           Effect;
    matched:          boolean;
    source:           AccessSource;
}

export enum Effect {
    Allow = "allow",
    Deny = "deny",
}
