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
 * How many items of a batch approval task are pending, approved and rejected, and whether
 * the run is still adding items.
 */
export interface BatchApprovalSummary {
    approved: number;
    /**
     * Whether batches of the run can still add items. Items are decided only once the run has
     * added all of them.
     */
    collecting: boolean;
    pending:    number;
    rejected:   number;
}
