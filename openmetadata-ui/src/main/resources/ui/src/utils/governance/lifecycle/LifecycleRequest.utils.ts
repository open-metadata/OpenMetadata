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
import { EntityStatus } from '../../../generated/entity/data/glossaryTerm';

/** Test id and menu key suffix for a stage, such as `deprecated` or `in-review`. */
export const stageKey = (stage: EntityStatus) =>
  stage.toLowerCase().replace(/\s+/g, '-');

/** What the status request dialog collects. */
export interface StatusRequestValues {
  stage: EntityStatus;
  reason: string;
}

/** The request the dialog raises: the picked stage and the reason without surrounding spaces. */
export const toStatusRequest = ({ stage, reason }: StatusRequestValues) => ({
  stage,
  reason: reason.trim(),
});
