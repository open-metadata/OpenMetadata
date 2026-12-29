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
 * Resource descriptor
 */
export interface ResourceDescriptor {
    /**
     * Display group for the policy editor. Rules store resource names only.
     */
    group?: string;
    /**
     * Whether the resource is internal to the system. The policy editor does not offer internal
     * resources for new rules, but policies that name them are still enforced.
     */
    internal?: boolean;
    /**
     * Name of the resource. For entity related resources, resource name is same as the entity
     * name. Some resources such as lineage are not entities but are resources.
     */
    name?: string;
    /**
     * List of operations supported by the resource.
     */
    operations?: Operation[];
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
