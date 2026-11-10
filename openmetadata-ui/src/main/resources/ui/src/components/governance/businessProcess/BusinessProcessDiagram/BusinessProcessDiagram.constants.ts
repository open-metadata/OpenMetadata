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
export const BPMN_MEDIA_TYPE = 'application/xml';
export const BPMN_ACCEPTED_FILE_TYPES = ['.bpmn', '.xml', BPMN_MEDIA_TYPE];

/** 412: another upload landed first; 428: the document appeared after this page loaded. */
export const PRECONDITION_STATUSES = [412, 428];
