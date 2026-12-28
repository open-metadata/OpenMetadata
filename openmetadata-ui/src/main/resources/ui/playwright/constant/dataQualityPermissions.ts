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
import {
  Effect,
  Operation,
} from '../../src/generated/entity/policies/accessControl/rule';
import { uuid } from '../utils/common';
import { ResourceEntity } from './permission';

type PolicyRule = {
  name: string;
  resources: string[];
  operations: string[];
  effect: string;
};

export const VIEW_RESULTS_POLICY: PolicyRule[] = [
  {
    name: `view-results-tc-${uuid()}`,
    resources: [ResourceEntity.TEST_CASE],
    operations: [Operation.ViewAll, Operation.ViewBasic],
    effect: Effect.Allow,
  },
  {
    name: `view-results-table-${uuid()}`,
    resources: [ResourceEntity.TABLE],
    operations: [Operation.ViewTests, Operation.ViewBasic],
    effect: Effect.Allow,
  },
  {
    name: `view-results-all-${uuid()}`,
    resources: [ResourceEntity.ALL],
    operations: [Operation.ViewBasic],
    effect: Effect.Allow,
  },
];

export const TABLE_EDIT_RESULTS_POLICY: PolicyRule[] = [
  {
    name: `table-edit-results-${uuid()}`,
    resources: [ResourceEntity.TABLE],
    operations: [
      Operation.EditTests,
      Operation.ViewAll,
      Operation.ViewBasic,
      Operation.ViewTests,
    ],
    effect: Effect.Allow,
  },
  {
    name: `table-edit-results-all-${uuid()}`,
    resources: [ResourceEntity.ALL],
    operations: [Operation.ViewBasic],
    effect: Effect.Allow,
  },
];
