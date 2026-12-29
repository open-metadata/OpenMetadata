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
 * A reviewer's decision on items of a batch approval task: the listed items, or every item
 * still pending.
 */
export interface DecideBatchItems {
    /**
     * Comment recorded with the decision.
     */
    comment?: string;
    decision: BatchItemDecision;
    /**
     * The items decided. Leave empty with remaining set to decide every item still pending.
     */
    itemIds?: string[];
    /**
     * Decide every item still pending, instead of the listed ones.
     */
    remaining?: boolean;
}

export enum BatchItemDecision {
    Approve = "Approve",
    Reject = "Reject",
}
