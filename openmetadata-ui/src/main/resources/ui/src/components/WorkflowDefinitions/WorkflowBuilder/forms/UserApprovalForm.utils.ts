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
import { EmptyAssigneeStrategy } from '../../../../generated/governance/workflows/elements/nodes/userTask/userApprovalTask';

interface StoredNoApproverSettings {
  cascadeOwners?: boolean;
  emptyAssigneeStrategy?: EmptyAssigneeStrategy;
}

/**
 * The strategy a stored step shows. The deprecated cascadeOwners flag with the admin fallback is
 * the serviceAndDomainOwners strategy
 * (ADR:2026-12-14-the-service-and-domain-owner-fallback-is-an-empty-assignee-strategy).
 */
export const readEmptyAssigneeStrategy = ({
  cascadeOwners,
  emptyAssigneeStrategy,
}: StoredNoApproverSettings): EmptyAssigneeStrategy =>
  cascadeOwners && emptyAssigneeStrategy === EmptyAssigneeStrategy.AssignAdmins
    ? EmptyAssigneeStrategy.ServiceAndDomainOwners
    : emptyAssigneeStrategy ?? EmptyAssigneeStrategy.None;

/**
 * Whether a save keeps the deprecated flag: only when it pairs with a strategy other than the
 * admin fallback, which no option shows, and that strategy is saved unchanged, so who is asked
 * does not change without the admin choosing it.
 */
export const keepsDeprecatedCascade = (
  stored: StoredNoApproverSettings,
  savedStrategy: EmptyAssigneeStrategy
): boolean =>
  Boolean(stored.cascadeOwners) &&
  readEmptyAssigneeStrategy(stored) !==
    EmptyAssigneeStrategy.ServiceAndDomainOwners &&
  savedStrategy === readEmptyAssigneeStrategy(stored);
