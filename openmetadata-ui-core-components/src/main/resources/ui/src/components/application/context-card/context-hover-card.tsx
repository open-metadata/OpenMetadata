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
import type { ReactNode } from 'react';
import type { HoverCardProps } from '../hover-card/hover-card';
import { HoverCard } from '../hover-card/hover-card';
import { ContextCard } from './context-card';
import type { ContextCardFamily, ContextCardTone } from './context-card.types';

export interface ContextHoverCardProps
  extends Omit<
    HoverCardProps,
    'content' | 'unstyled' | 'arrow' | 'className' | 'isTabbableContent'
  > {
  family: ContextCardFamily;
  tone?: ContextCardTone;
  /** The card's slots: `ContextCard.Status`, `.Header`, `.Description`, … */
  card: ReactNode;
}

/**
 * An entity hover card: the `HoverCard` overlay (delays, keyboard focus, Esc,
 * non-modal placement) with its own surface dropped, so the `ContextCard`
 * draws the family surface itself. No arrow: its fill could not follow the wash.
 * Its links are in the Tab order after the trigger
 * (ADR:2026-12-11-the-entity-hover-card-links-what-it-names).
 */
export const ContextHoverCard = ({
  family,
  tone,
  card,
  children,
  ...hoverCardProps
}: ContextHoverCardProps) => (
  <HoverCard
    {...hoverCardProps}
    isTabbableContent
    unstyled
    content={
      <ContextCard family={family} tone={tone}>
        {card}
      </ContextCard>
    }>
    {children}
  </HoverCard>
);
