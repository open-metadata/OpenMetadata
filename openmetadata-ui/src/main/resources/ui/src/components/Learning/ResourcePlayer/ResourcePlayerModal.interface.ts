/*
 *  Copyright 2024 Collate.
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

import type { BadgeColors } from '@openmetadata/ui-core-components';
import { ReactNode } from 'react';
import { LearningResource } from '../../../rest/learningResourceAPI';

export interface ResourcePlayerModalProps {
  open: boolean;
  resource: LearningResource;
  onClose: () => void;
}

export interface ResourcePlayerBadge {
  label: string;
  color: BadgeColors;
}

export interface ResourcePlayerHeaderContent {
  title: string;
  description?: string;
  /** Coloured badges beside the title. */
  badges: ResourcePlayerBadge[];
  /** Grey chips on the row under the description. */
  chips: string[];
  /** Shown left of the fullscreen and close buttons, e.g. date and duration. */
  meta?: ReactNode;
}

export interface ResourcePlayerFrameProps {
  header: ResourcePlayerHeaderContent;
  /** Renders a close button in the header when set. */
  onClose?: () => void;
  className?: string;
  children: ReactNode;
}

export interface ResourcePlayerDialogProps {
  /** The dialog's accessible name: the title of what it plays. */
  'aria-label': string;
  isOpen: boolean;
  /** Runs on the close button, Escape and a click outside. */
  onClose: () => void;
  'data-testid': string;
  children: ReactNode;
}
