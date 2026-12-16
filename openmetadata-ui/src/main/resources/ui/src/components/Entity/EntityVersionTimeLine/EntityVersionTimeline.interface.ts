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
import type { ReactNode } from 'react';
import { EntityType } from '../../../enums/entity.enum';
import { ChangeDescription } from '../../../generated/entity/type';
import { EntityHistory } from '../../../generated/type/entityHistory';

export type EntityVersionTimelineProps = {
  versionList: EntityHistory;
  currentVersion: string;
  versionHandler: (v: string) => void;
  onBack: () => void;
  entityType?: EntityType;
  /** Version number → name shown in place of `v1.2`, with the number kept beside it. */
  versionLabels?: ReadonlyMap<number, string>;
};

export type EntityVersionButtonProps = {
  version: {
    updatedBy: string;
    impersonatedBy?: string;
    version: string | number;
    changeDescription: ChangeDescription;
    updatedAt: number;
    glossary: string;
  };
  onVersionSelect: (v: string) => void;
  selected: boolean;
  isMajorVersion: boolean;
  className?: string;
  summary?: ReactNode;
};

export type VersionButtonProps = {
  version: Pick<
    EntityVersionButtonProps['version'],
    'updatedBy' | 'impersonatedBy' | 'version' | 'updatedAt'
  >;
  /** Omit for a read-only row. */
  onVersionSelect?: (v: string) => void;
  selected?: boolean;
  isMajorVersion?: boolean;
  isCurrent?: boolean;
  /** Keep the connector on the last row of its list because more rows follow elsewhere. */
  hasNext?: boolean;
  label?: string;
  /** Rendered at the end of the title row, e.g. a Restore button. */
  action?: ReactNode;
  className?: string;
  summary?: ReactNode;
};
