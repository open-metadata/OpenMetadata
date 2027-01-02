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

import classNames from 'classnames';
import { INBOX_RECESSED_SURFACE_CLASS } from '../inbox.utils';

export const BEFORE_CLASS = classNames(
  INBOX_RECESSED_SURFACE_CLASS,
  'tw:min-w-0 tw:flex-1 tw:px-3.5 tw:py-1.5'
);
export const AFTER_CLASS = 'tw:min-w-0 tw:flex-1 tw:px-3.5 tw:py-1.5';

export const VIRTUAL_ROW_THRESHOLD = 50;
export const COMPARISON_HEIGHT = 480;
export const ESTIMATED_ROW_HEIGHT = 40;
