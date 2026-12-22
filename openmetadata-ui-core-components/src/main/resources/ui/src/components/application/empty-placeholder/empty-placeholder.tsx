/*
 *  Copyright 2025 Collate.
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
import type { ReactNode } from 'react';
import { Typography } from '@/components/foundations/typography';
import { BlankEmptyPlaceholder } from './blank-empty-placeholder';
import type {
  EmptyPlaceholderFeature,
  EmptyPlaceholderIcon,
  EmptyPlaceholderShellProps,
} from './empty-placeholder-shell';
import { FeaturesEmptyPlaceholder } from './features-empty-placeholder';

export type {
  EmptyPlaceholderAction,
  EmptyPlaceholderFeature,
  EmptyPlaceholderIcon,
  EmptyPlaceholderShellProps,
} from './empty-placeholder-shell';

export type EmptyPlaceholderVariant = 'blank' | 'features';

export type EmptyPlaceholderSize = 'sm' | 'md';

export interface EmptyPlaceholderProps
  extends Omit<EmptyPlaceholderShellProps, 'children'> {
  /** Selects the layout. 'blank' = icon + title + description; 'features' = feature columns */
  variant?: EmptyPlaceholderVariant;
  /** Icon rendered above the title (only in the 'blank' variant) */
  icon?: EmptyPlaceholderIcon;
  title?: ReactNode;
  description?: ReactNode;
  /** Feature columns rendered in the 'features' variant */
  features?: EmptyPlaceholderFeature[];
  /**
   * 'sm' renders the title (or description) as one muted line in normal flow,
   * for compact hosts such as right-panel widgets: no icon, no actions, and
   * no positioned host needed.
   */
  size?: EmptyPlaceholderSize;
}

/**
 * **What it is:** the empty, no-results, error or no-access state of an area. `variant="features"`
 * explains a feature with feature cards and actions.
 *
 * **Use for** any list, table or panel with nothing to show. In OpenMetadata, call its prefilled
 * wrappers (`NoDataPlaceholder`, `FeaturesPlaceholder`, `SomethingWentWrongPlaceholder`). The
 * host needs `tw:relative` and a height.
 *
 * **Typography:** blank — title 14/600, description 12/400 secondary; features — title 18/600,
 * description 14/400.
 */
export const EmptyPlaceholder = ({
  variant = 'blank',
  icon,
  title,
  description,
  features,
  size = 'md',
  ...shellProps
}: EmptyPlaceholderProps) => {
  let node: ReactNode;
  if (size === 'sm') {
    node = (
      <Typography
        className={shellProps.className}
        color="secondary"
        data-testid="empty-placeholder"
        size="text-xs">
        {title ?? description}
      </Typography>
    );
  } else if (variant === 'features') {
    node = (
      <FeaturesEmptyPlaceholder
        description={description}
        features={features}
        title={title}
        {...shellProps}
      />
    );
  } else {
    node = (
      <BlankEmptyPlaceholder
        description={description}
        icon={icon}
        title={title}
        {...shellProps}
      />
    );
  }

  return node;
};
