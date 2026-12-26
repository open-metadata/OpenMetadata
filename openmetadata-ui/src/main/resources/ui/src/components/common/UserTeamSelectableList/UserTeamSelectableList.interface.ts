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
import { ReactNode } from 'react';
import { Placement } from 'react-aria-components';
import { EntityReference } from '../../../generated/entity/teams/user';

type MultipleUserTeam = {
  user: boolean;
  team: boolean;
};

type PopoverControlProps = {
  open?: boolean;
  onOpenChange?: (open: boolean) => void;
};

export interface UserSelectDropdownProps {
  hasPermission: boolean;
  owner?: EntityReference[];
  onUpdate: (updatedUser?: EntityReference[]) => void | Promise<void>;
  onClose?: () => void;
  children?: ReactNode;
  popoverProps?: PopoverControlProps;
  multiple?: MultipleUserTeam;
  label?: string;
  previewSelected?: boolean;
  /** Hide the Teams tab so only the Users list shows. Defaults to true. */
  showTeamsTab?: boolean;
  listHeight?: number;
  tooltipText?: string;
  overlayClassName?: string;
  /** data-testid for the built-in edit trigger. Defaults to 'edit-owner'. */
  triggerDataTestId?: string;
  /** Classes for the span wrapping a `children` trigger. */
  triggerClassName?: string;
  /**
   * Offer only these users and teams: the tabs, their counts and the search
   * work on this list instead of the user and team search indexes.
   */
  options?: EntityReference[];
  /** Where the picker opens from its trigger. Defaults to 'bottom end'. */
  placement?: Placement;
}
