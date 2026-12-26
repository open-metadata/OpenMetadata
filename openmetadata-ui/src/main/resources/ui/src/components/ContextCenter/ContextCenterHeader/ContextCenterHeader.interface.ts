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
  BreadcrumbItemType,
  PageHeaderProps,
} from '@openmetadata/ui-core-components';
import React from 'react';

export interface ContextCenterHeaderProps {
  /** Crumb items after the implicit home crumb. Last item is the current page (no href). */
  breadcrumbs: Omit<BreadcrumbItemType, 'id'>[];
  title: string;
  subtitle?: string;
  /** Leading visual beside the title, such as a file's type icon. */
  icon?: PageHeaderProps['icon'];
  /** Shown beside the title, such as a file's status. */
  badge?: PageHeaderProps['badge'];
  hasPermission?: boolean;
  className?: string;
  onCreateArticle?: () => void;
  onUploadFile?: () => void;
  /** Replaces the default action buttons with a custom slot */
  actionsSlot?: React.ReactNode;
  searchQuery?: string;
  searchPlaceholder?: string;
  onSearch?: (value: string) => void;
}
