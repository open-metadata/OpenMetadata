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
import type { FC, HTMLAttributes, ReactNode } from 'react';
import type { OwnerDetails } from '../owner/owner-utils';

/**
 * The entity family. It picks the header wash and the icon tile colour:
 * data assets blue, services and hierarchy gray-blue, governance blue-light,
 * people purple, quality indigo, AI and automation fuchsia, apps, work and
 * content pink.
 */
export type ContextCardFamily =
  | 'data'
  | 'service'
  | 'governance'
  | 'people'
  | 'quality'
  | 'ai'
  | 'app';

/** Overrides the family colour. Only the quality family's wash follows its status. */
export type ContextCardTone = 'error' | 'warning' | 'success';

export interface ContextCardProps extends HTMLAttributes<HTMLDivElement> {
  family: ContextCardFamily;
  tone?: ContextCardTone;
  children?: ReactNode;
}

export type ContextCardStatusType =
  | 'success'
  | 'warning'
  | 'error'
  | 'brand'
  | 'gray'
  | 'deleted';

export interface ContextCardStatusProps {
  status: ContextCardStatusType;
  /** The short phrase. Defaults to "Deleted" for the deleted status. */
  label?: ReactNode;
  /** When the status started; shown relative under 7 days, exact on hover. */
  time?: Date | number | string;
}

export interface ContextCardHeaderProps {
  /** An entity glyph drawn in the family tile, or a node (an `Avatar`) drawn as is. */
  icon?: FC<{ className?: string }> | ReactNode;
  /**
   * A logo drawn in the family tile in place of the glyph, such as a service's
   * connector logo. The glyph `icon` stays the fallback if the image fails.
   */
  iconSrc?: string;
  /** The entity type, read out for the icon tile. */
  typeLabel?: string;
  /**
   * displayName, else name. A node only when the title is itself a control,
   * such as a link to a person's profile; it then carries `data-card-control`.
   */
  title: ReactNode;
  /** Beside the title, such as a person's "Admin" badge. */
  titleBadge?: ReactNode;
  /** Parent hierarchy, outermost first. */
  path?: string[];
}

export interface ContextCardDescriptionProps {
  /** Markdown; the card shows its visible text. */
  text?: string | null;
  /** The entity's details page, offered when the text is clamped. */
  viewMoreHref?: string;
  onViewMore?: () => void;
}

export interface ContextCardPill {
  id?: string;
  label: string;
  /**
   * Numbers are shown compact. A `Date` is shown like the status time: relative
   * under 7 days ("3 days ago"), a date after that.
   */
  value?: ReactNode | number | Date;
  /** Colours the value when it needs attention. */
  tone?: ContextCardTone;
  /** The fact needs another request: shows a skeleton. */
  isLoading?: boolean;
  /** The fact failed to load: shows "--" with this reason on hover. */
  unavailableReason?: string;
  /** The page of what the value names, such as the tier's tag. */
  href?: string;
}

export interface ContextCardPillsProps {
  pills: ContextCardPill[];
}

export interface ContextCardChip {
  id: string;
  /** Named in the "+N" tooltip when the chip is hidden. */
  name: string;
  /** The chip: a `ClassificationTag`, `GlossaryTag`, `DomainTag`, … */
  node: ReactNode;
}

export type ContextCardRow =
  | {
      kind: 'people';
      id: string;
      label: string;
      people: OwnerDetails[];
      /** The owner row of a data asset stays and shows "--" when empty. */
      showWhenEmpty?: boolean;
      /** The people do not link to their profiles, as on a deleted entity's card. */
      isStatic?: boolean;
    }
  | {
      kind: 'chips';
      id: string;
      label: string;
      chips: ContextCardChip[];
    }
  | {
      kind: 'custom';
      id: string;
      label: string;
      content: ReactNode;
    };

export interface ContextCardRowsProps {
  rows: ContextCardRow[];
}

export interface ContextCardPagerProps {
  /** 1-based. */
  page: number;
  total: number;
  onPageChange: (page: number) => void;
  /** What the items are, e.g. "2 failing tests". */
  label?: ReactNode;
}

export interface ContextCardVisualProps {
  children?: ReactNode;
  /** `row` wraps badges (data type, HTTP method); `col` stacks full-width bars and steps. @default 'row' */
  direction?: 'row' | 'col';
}

/** A one-line preview of code, such as a query's SQL; the rest ellipsizes. */
export interface ContextCardCodeProps {
  children?: string;
}

export interface ContextCardToneProps {
  tone: ContextCardTone;
}

export interface ContextCardStripProps {
  /** @default 'error' */
  tone?: ContextCardTone;
  /** One line, e.g. "Incident · Assigned · Severity 3 · Aaron Johnson". */
  children: ReactNode;
}
