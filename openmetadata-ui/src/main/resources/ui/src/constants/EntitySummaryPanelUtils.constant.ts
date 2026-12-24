/*
 *  Copyright 2023 Collate.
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
export const SummaryListHighlightKeys = [
  'columns.name',
  'columns.children.name',
  'synonyms',
  'dataModel.columns.name',
  'dataModel.columns.description',
  'dataModel.columns.children.name',
  'charts.name',
  'charts.description',
  'tasks.name',
  'tasks.description',
  'mlFeatures.name',
  'mlFeatures.description',
];

// Muted empty-state text in the entity summary panel sections.
export const NO_DATA_PLACEHOLDER_CLASS_NAME = 'tw:text-xs tw:text-quaternary';

// Summary-panel sections (domains, owners) share a bottom rule and header row.
// Dark keeps the subtle border the legacy @grey-15 remapped to.
export const SUMMARY_SECTION_CLASS_NAME =
  'tw:border-b-[0.6px] tw:border-utility-gray-blue-100 tw:pb-4 tw:dark:border-subtle';
export const SUMMARY_SECTION_HEADER_CLASS_NAME =
  'tw:mb-3 tw:flex tw:items-center tw:gap-2 tw:px-3.5';
export const OWNERS_SECTION_CLASS_NAME = `owners-section ${SUMMARY_SECTION_CLASS_NAME}`;
export const OWNERS_HEADER_CLASS_NAME = `owners-header ${SUMMARY_SECTION_HEADER_CLASS_NAME}`;
export const OWNERS_CONTENT_CLASS_NAME = 'owners-content tw:px-3.5';
