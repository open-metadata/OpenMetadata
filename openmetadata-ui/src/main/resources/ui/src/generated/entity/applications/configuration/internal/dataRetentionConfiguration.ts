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
export interface DataRetentionConfigurationClass {
    /**
     * Enter the retention period for comments on Activity Events in days. Use 0 to retain
     * activity comments forever.
     */
    activityCommentsRetentionPeriod: number;
    /**
     * Enter the retention period in days for activity stream events: the entity change entries
     * shown in the activity feed. Events older than this are deleted, except those with
     * comments, which stay until the Activity Comments retention removes their comments. Use 0
     * to retain them forever.
     */
    activityStreamRetentionPeriod?: number;
    /**
     * Enter the retention period for Activity Threads of type = 'Conversation' records in days
     * (e.g., 30 for one month, 60 for two months).
     */
    activityThreadsRetentionPeriod: number;
    /**
     * Enter the retention period for Audit Log entries in days (e.g., 90 for three months).
     */
    auditLogRetentionPeriod: number;
    /**
     * Enter the retention period for change event records in days (e.g., 7 for one week, 30 for
     * one month).
     */
    changeEventRetentionPeriod: number;
    /**
     * Retention periods for cleanups contributed by distributions built on OpenMetadata, keyed
     * by the extension's name. OpenMetadata never reads these values; it hands them to the
     * registered DataRetentionExtension, which decides what a missing key means.
     */
    extensions?: any;
    /**
     * Enter the retention period for Profile Data in days (e.g., 30 for one month, 60 for two
     * months).
     */
    profileDataRetentionPeriod: number;
    /**
     * Enter the retention period for Test Case Results in days (e.g., 30 for one month, 60 for
     * two months).
     */
    testCaseResultsRetentionPeriod: number;
    /**
     * Enter the retention period in days for the run history of governance workflows. A
     * finished run older than this is deleted with its stages, but the latest run of each
     * workflow for every entity is always kept. Use 0 to retain the history forever.
     */
    workflowInstanceRetentionPeriod?: number;
    /**
     * Enter the retention period in days for automation Workflows: the short-lived records left
     * behind by test connection, query runner and reverse ingestion runs. Use 0 to retain them
     * forever.
     */
    workflowRetentionPeriod?: number;
}
