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
  AppModeAi,
  AppModeClassic,
} from '@openmetadata/ui-core-components/icons';
import brandClassBase from '../../utils/BrandData/BrandClassBase';

// Collate swaps the whole BrandClassBase module for its own class, so the method
// is absent there until it defines it; its own mark is the right fallback.
// ADR:2026-12-21-app-mode-switcher-icons-are-a-brand-class-hook
export const getAppModeIcons = () =>
  brandClassBase.getAppModeIcons?.() ?? {
    classic: AppModeClassic,
    ai: AppModeAi,
  };
