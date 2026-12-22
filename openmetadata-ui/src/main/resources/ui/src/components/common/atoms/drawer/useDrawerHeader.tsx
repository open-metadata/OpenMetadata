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

import { FeaturedIcon, SlideoutMenu } from '@openmetadata/ui-core-components';
import { FC, ReactNode, useMemo } from 'react';

export interface DrawerHeaderConfig {
  title?: string | ReactNode;
  /** Secondary line under the title. */
  subtitle?: ReactNode;
  /** Glyph shown in a featured icon before the title. */
  icon?: FC<{ className?: string }>;
  showCloseButton?: boolean;
  onClose?: () => void;
  actions?: ReactNode;
  className?: string;
}

export const useDrawerHeader = (config: DrawerHeaderConfig = {}) => {
  const {
    title,
    subtitle,
    icon,
    showCloseButton = true,
    onClose,
    actions,
    className,
  } = config;

  // Core sets the guide's title and subtitle type; this only adds the icon tile and actions.
  const drawerHeader = useMemo(
    () => (
      <SlideoutMenu.Header
        className={className}
        icon={
          icon && (
            <FeaturedIcon color="gray" icon={icon} size="sm" theme="modern" />
          )
        }
        showCloseButton={showCloseButton}
        subtitle={subtitle}
        title={title}
        titleTestId="form-heading"
        onClose={onClose}>
        {actions && (
          <div className="tw:flex tw:items-center tw:gap-1">{actions}</div>
        )}
      </SlideoutMenu.Header>
    ),
    [title, subtitle, icon, showCloseButton, onClose, actions, className]
  );

  return {
    drawerHeader,
  };
};
