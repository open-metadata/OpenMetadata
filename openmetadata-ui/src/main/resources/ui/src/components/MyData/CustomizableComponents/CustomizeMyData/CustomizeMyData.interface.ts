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

import { Persona } from '../../../../generated/entity/teams/persona';
import { Page } from '../../../../generated/system/ui/page';
import { WidgetConfig } from '../../../../interface/customization.interface';
import type { PersonaAppMode } from '../../../discovery/personal-space/Profile/tabs/personas/Personas.types';

export interface CustomizeMyDataProps {
  personaDetails?: Persona;
  isGlossary?: boolean;
  initialPageData: Page | null;
  backgroundColor?: string;
  onSaveLayout: (page?: Page) => Promise<void>;
  onBackgroundColorUpdate?: (color?: string) => Promise<void>;
  /**
   * Set when the visual customize mode hosts the editor: that mode has its own
   * bar for save, reset and leaving, so the editor renders only the page.
   */
  embeddedMode?: PersonaAppMode;
  /** Reports each layout of the embedded Home editor. */
  onLayoutChange?: (layout: WidgetConfig[]) => void;
}
