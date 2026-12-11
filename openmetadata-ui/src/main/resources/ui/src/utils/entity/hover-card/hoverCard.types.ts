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
import type {
  ContextCardPill,
  ContextCardStatusType,
  ContextCardTone,
} from '@openmetadata/ui-core-components';
import type { TFunction } from 'i18next';
import type { EntityReference } from '../../../generated/entity/type';
import type { TagLabel } from '../../../generated/type/tagLabel';

export interface HoverCardStatus {
  status: ContextCardStatusType;
  label?: string;
  time?: number;
}

/** A one-line notice below the card, such as the most severe open incident. */
export interface HoverCardStrip {
  tone: ContextCardTone;
  label: string;
}

export interface HoverCardBadge {
  id: string;
  label: string;
  color: 'blue' | 'gray' | 'success' | 'warning' | 'error';
}

/**
 * A bar under the header, such as a test suite's pass rate or a KPI's progress
 * towards its target. `value` is a share of `max`.
 */
export interface HoverCardProgress {
  id: string;
  /** Above the bar on the left; omitted, the value text sits beside the bar. */
  label?: string;
  valueText: string;
  value: number;
  max: number;
  /** The bar's colour; the brand colour when omitted. */
  tone?: 'success' | 'warning' | 'error';
  /** A bar (the default), or a ring with the value text inside, such as a KPI's. */
  shape?: 'bar' | 'circle';
}

/** A labelled row. Empty rows are hidden by the card, and only the first two stay. */
export type HoverCardRow =
  | {
      kind: 'people';
      id: string;
      label: string;
      people: EntityReference[];
      /** The owner row of a data asset stays and shows "--". */
      showWhenEmpty?: boolean;
    }
  | {
      kind: 'tags';
      id: string;
      label: string;
      tags: TagLabel[];
    }
  | {
      kind: 'domains';
      id: string;
      label: string;
      domains: EntityReference[];
    }
  | {
      kind: 'metrics';
      id: string;
      label: string;
      metrics: EntityReference[];
    }
  | {
      /** Plain name chips, such as a person's roles or persona. */
      kind: 'refs';
      id: string;
      label: string;
      refs: EntityReference[];
    }
  | {
      /** A single value such as a storage path. Omit the row when there is no value. */
      kind: 'text';
      id: string;
      label: string;
      text: string;
    };

/**
 * The entity a pill's value names. The card turns it into a link to that
 * entity's page, so configs need neither React nor the app's routes.
 */
export interface HoverCardLinkTarget {
  type: string;
  fqn: string;
}

/** A pill links through `linksTo` only; the card builds the `href` itself. */
export interface HoverCardPill extends Omit<ContextCardPill, 'href'> {
  linksTo?: HoverCardLinkTarget;
}

/**
 * What one card shows, as data. A config builds it from the entity; the card
 * component turns it into `ContextCard` slots, so configs stay free of React.
 */
export interface HoverCardView {
  /** Picks the icon in the tile; the card component owns the type → icon map. */
  entityType: string;
  /** A logo in the icon tile in place of the type glyph, such as a service's connector. */
  iconSrc?: string;
  /** A person's login: the card shows their avatar in place of the icon tile. */
  avatarName?: string;
  /** An app's name: the tile shows that app's own icon, as its settings page does. */
  appName?: string;
  typeLabel: string;
  title: string;
  /** Beside the title, such as a user's "Admin". */
  titleBadge?: HoverCardBadge;
  path: string[];
  status?: HoverCardStatus;
  /**
   * The wash and icon tile take the status tone (error, warning, success) in
   * place of the family colour, as the quality cards do: what failed is the
   * first thing to see.
   */
  tintByStatus?: boolean;
  description?: string;
  badges?: HoverCardBadge[];
  /** Text beside the badges, such as an endpoint's path after its method. */
  visualText?: string;
  /** Tag chips beside the badges, such as a tag card's own chip in its colour. */
  visualTags?: TagLabel[];
  /** A one-line code preview, such as a query's SQL. */
  code?: string;
  progress?: HoverCardProgress;
  pills: HoverCardPill[];
  rows: HoverCardRow[];
  strip?: HoverCardStrip;
}

/** What a live fact adds to the card once its request succeeds. */
export interface HoverCardFactResult {
  status?: HoverCardStatus;
  pills?: ContextCardPill[];
  strip?: HoverCardStrip;
}

/**
 * A fact that needs a request beyond the entity itself (test results, the
 * latest profile). Its pills show a skeleton until it loads and "--" with a
 * reason if it fails; its status line appears only when it succeeds.
 */
export interface HoverCardLiveFact<E = unknown> {
  id: string;
  /** The pills it fills, in order, so the card keeps its shape while it loads. */
  pills: (t: TFunction) => Array<Pick<ContextCardPill, 'id' | 'label'>>;
  /** null when the fact does not apply to this entity, e.g. a table with no tests. */
  load: (
    entity: E,
    fqn: string,
    t: TFunction
  ) => Promise<HoverCardFactResult> | null;
}

/** The family colour is not here: see `EntityUtilClassBase.getHoverCardFamily`. */
export interface HoverCardConfig<E = unknown> {
  /** What the GET-by-FQN asks for. */
  fields: string;
  /**
   * How to fetch the entity, when `entityUtilClassBase.getEntityByFqn` has no
   * handler for the type (a column has its own endpoint).
   */
  fetch?: (fqn: string, fields: string) => Promise<E>;
  /**
   * Where View more leads, when it is not `getEntityLink(entityType, fqn)`
   * (a column opens its table's schema tab). Return undefined for no View more.
   * `entity` is there once it has loaded, for a type whose page depends on it
   * (an observability alert and a notification alert live on different pages).
   */
  viewMoreHref?: (fqn: string, entity?: E) => string | undefined;
  toCard: (entity: E, fqn: string, t: TFunction) => HoverCardView;
  liveFacts?: Array<HoverCardLiveFact<E>>;
}
