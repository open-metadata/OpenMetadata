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
import { Access } from '../../../../generated/api/data/businessProcessUsage';

export const PROCESS_ACCESS_LABEL_KEYS: Record<Access, string> = {
  [Access.Calls]: 'label.calls',
  [Access.Performs]: 'label.performs',
  [Access.Reads]: 'label.reads',
  [Access.Runs]: 'label.runs',
  [Access.Writes]: 'label.writes',
};
