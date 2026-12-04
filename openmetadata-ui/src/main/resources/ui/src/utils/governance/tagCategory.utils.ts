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

// Kept free of entity helpers so a module that only needs to recognise a tier
// or certification tag (the hover-card registry, every entity route) does not
// load TablePureUtils' field extractors with it.
import { FQN_SEPARATOR_CHAR } from '../../constants/char.constants';
import {
  CERTIFICATION_CATEGORY,
  TIER_CATEGORY,
} from '../../constants/constants';

export const isTierTag = (tagFQN: string) =>
  tagFQN.startsWith(`${TIER_CATEGORY}${FQN_SEPARATOR_CHAR}`);

export const isCertificationTag = (tagFQN: string) =>
  tagFQN.startsWith(`${CERTIFICATION_CATEGORY}${FQN_SEPARATOR_CHAR}`);
