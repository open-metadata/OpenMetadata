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
 * Object to send Status responses about your Ingestion Pipelines ops.
 */
export interface PipelineServiceClientResponse {
    /**
     * Status code
     */
    code: number;
    /**
     * Orchestration platform used by the Pipeline Service Client.
     */
    platform: string;
    /**
     * Extra information to be sent back to the client, such as error traces.
     */
    reason?: string;
    /**
     * Identifier of the run that was just triggered. Only set by orchestrators that mint the
     * run ID themselves, which lets the server record the `queued` status instead of polling
     * the orchestrator for it.
     */
    runId?: string;
    /**
     * Ingestion version being used.
     */
    version?: string;
    /**
     * For a schedule pause or resume, whether the schedule was running before the call. Not set
     * when the orchestrator cannot tell.
     */
    wasRunning?: boolean;
}
