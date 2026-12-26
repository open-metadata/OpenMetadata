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
  get,
  isEmpty,
  isEqual,
  isNil,
  isPlainObject,
  isUndefined,
  keyBy,
  map,
  mapValues,
  omit,
  omitBy,
  pick,
  sortBy,
} from 'lodash';
import {
  DEFAULT_LANDING_PAGE,
  DEFAULT_PAGE_VIEW_MODE,
  LANDING_PAGE_SECTIONS,
  ViewModePage,
  VIEW_MODE_PAGES,
} from '../../constants/platform/personaAppLayout.constants';
import { Document } from '../../generated/entity/docStore/document';
import { Persona } from '../../generated/entity/teams/persona';
import { Page } from '../../generated/system/ui/page';
import {
  PageViewMode,
  PersonaPreferences,
} from '../../generated/type/personaPreferences';

export type PersonaAppLayoutPreferences = Pick<
  PersonaPreferences,
  'appMode' | 'defaultLandingPage' | 'defaultViewModes'
>;

const APP_LAYOUT_PREFERENCE_KEYS: Array<keyof PersonaAppLayoutPreferences> = [
  'appMode',
  'defaultLandingPage',
  'defaultViewModes',
];

const getPageEntries = (document?: Document | null): unknown[] | undefined => {
  const pages = document?.data?.pages as unknown;

  return Array.isArray(pages) ? pages : undefined;
};

const isPersonaPage = (value: unknown): value is Page =>
  typeof value === 'object' &&
  value !== null &&
  typeof (value as { pageType?: unknown }).pageType === 'string';

export const getPersonaPage = (
  document: Document | null | undefined,
  pageType: string | null | undefined
): Page | undefined => {
  if (!pageType) {
    return undefined;
  }

  return getPageEntries(document)?.find(
    (page): page is Page => isPersonaPage(page) && page.pageType === pageType
  );
};

export const normalizePersonaDocument = (document: Document): Document => {
  const pageEntries = getPageEntries(document);

  if (!pageEntries) {
    return document;
  }

  const pages = pageEntries.filter(isPersonaPage);

  if (pages.length === pageEntries.length) {
    return document;
  }

  return {
    ...document,
    data: {
      ...document.data,
      pages,
    },
  };
};

// An entry that sets nothing, or a page's view to the default one, is the same
// as no entry.
const toComparablePreferences = (preferences: PersonaPreferences[] = []) =>
  preferences
    .map(({ personaName: _name, defaultViewModes, ...rest }) => {
      const viewModes = omitBy(
        defaultViewModes,
        (view) => isNil(view) || view === DEFAULT_PAGE_VIEW_MODE
      );

      return {
        ...omitBy(rest, isNil),
        ...(isEmpty(viewModes) ? {} : { defaultViewModes: viewModes }),
      };
    })
    .filter((entry) => !isEmpty(omit(entry, 'personaId')));

// Page order and unset keys do not change what a member sees.
const toComparableData = (document?: Document) => ({
  ...omitBy(document?.data, isNil),
  personaPreferences: toComparablePreferences(
    document?.data?.personaPreferences
  ),
  pages: sortBy((document?.data?.pages ?? []) as Page[], 'pageType'),
});

/** Whether two layout documents show a member the same app. */
export const hasSameLayoutData = (first?: Document, second?: Document) =>
  isEqual(toComparableData(first), toComparableData(second));

type LayoutPart = Record<string, unknown>;

/**
 * With `isSparse`, a missing part is the same as an empty one, so both sides can
 * add to it. Without it, a missing part is one that was removed, such as a page.
 */
const mergePart = (
  base: unknown,
  changed: unknown,
  latest: unknown,
  isSparse = false
): unknown => {
  if (isEqual(base, changed)) {
    return latest;
  }
  const parts = [base, changed, latest].map((part) =>
    isSparse ? part ?? {} : part
  );
  if (!parts.every(isPlainObject)) {
    return changed;
  }
  const [from, to, onto] = parts as LayoutPart[];
  const merged = omitBy(
    mapValues({ ...onto, ...from, ...to }, (_, key) =>
      mergePart(
        from[key],
        to[key],
        onto[key],
        isSparse || key === 'personaPreferences'
      )
    ),
    isUndefined
  );

  return isSparse && isEmpty(merged) ? undefined : merged;
};

const toKeyedData = (document: Document): LayoutPart => {
  // The editors leave `undefined` keys that are gone once stored; without this
  // they would count as edits.
  const data: Document['data'] = JSON.parse(
    JSON.stringify(normalizePersonaDocument(document).data ?? {})
  );

  return {
    ...data,
    pages: keyBy(data.pages as Page[] | undefined, 'pageType'),
    personaPreferences: keyBy(
      data.personaPreferences as PersonaPreferences[] | undefined,
      'personaId'
    ),
  };
};

/**
 * Carries the edits made between `base` and `draft` over to `latest`, so saving
 * them keeps what others saved meanwhile. Where both changed the same setting,
 * the draft wins.
 */
export const rebasePersonaDocument = (
  base: Document,
  draft: Document,
  latest: Document
): Document => {
  const baseData = toKeyedData(base);
  const draftData = toKeyedData(draft);
  const { pages, personaPreferences, ...rest } = mergePart(
    baseData,
    draftData,
    toKeyedData(latest)
  ) as LayoutPart;
  // The ids of an entry removed in the draft or in `latest` did not survive the
  // merge, though settings changed on the other side did.
  const preferences = map(
    personaPreferences as Record<string, PersonaPreferences> | undefined,
    (entry, personaId) => ({
      ...pick(
        get(draftData.personaPreferences, personaId) ??
          get(baseData.personaPreferences, personaId),
        ['personaId', 'personaName']
      ),
      ...entry,
    })
  );

  return {
    ...latest,
    data: {
      ...rest,
      pages: Object.values(pages as LayoutPart),
      ...(isEmpty(preferences) ? {} : { personaPreferences: preferences }),
    },
  };
};

export const updatePersonaDocumentPage = (
  document: Document,
  pageType: string,
  newPage?: Page
): Document => {
  const pageEntries = getPageEntries(document);
  const pages = pageEntries?.filter(isPersonaPage) ?? [];
  const hasPage = pages.some((page) => page.pageType === pageType);
  const hasInvalidPage =
    pageEntries !== undefined && pageEntries.length !== pages.length;

  if (!newPage && !hasPage && !hasInvalidPage) {
    return document;
  }

  let updatedPages: Page[];

  if (!newPage) {
    updatedPages = pages.filter((page) => page.pageType !== pageType);
  } else if (hasPage) {
    updatedPages = pages.map((page) =>
      page.pageType === pageType ? newPage : page
    );
  } else {
    updatedPages = [...pages, newPage];
  }

  return {
    ...document,
    data: {
      ...document.data,
      pages: updatedPages,
    },
  };
};

export const getPersonaPreferences = (
  document: Document | null | undefined,
  personaId: string | undefined
): PersonaPreferences | undefined =>
  (
    document?.data?.personaPreferences as PersonaPreferences[] | undefined
  )?.find((entry) => entry.personaId === personaId);

/**
 * Replaces the persona's App Layout preferences. An undefined field is removed
 * rather than stored, so "no value" keeps meaning "fall through to the next
 * default" (see `resolveEffectiveAppMode` and `resolvePersonaLandingPage`).
 */
export const updatePersonaAppLayout = (
  preferences: PersonaPreferences[],
  persona: Pick<Persona, 'id' | 'name'>,
  changes: PersonaAppLayoutPreferences
): PersonaPreferences[] => {
  const values = omitBy(changes, isUndefined);
  const hasEntry = preferences.some((entry) => entry.personaId === persona.id);

  if (!hasEntry) {
    return Object.keys(values).length
      ? [
          ...preferences,
          { personaId: persona.id, personaName: persona.name, ...values },
        ]
      : preferences;
  }

  return preferences.map((entry) =>
    entry.personaId === persona.id
      ? { ...omit(entry, APP_LAYOUT_PREFERENCE_KEYS), ...values }
      : entry
  );
};

export const isLandingPageOption = (path?: string): path is string =>
  LANDING_PAGE_SECTIONS.some((section) =>
    section.options.some((option) => option.path === path)
  );

/**
 * Where a user of this persona lands when they open the app. Only paths from
 * the curated option list are honoured, so a stale or hand-edited value falls
 * back to Home instead of navigating somewhere unexpected.
 */
export const resolvePersonaLandingPage = (
  document: Document | null | undefined,
  personaId: string | undefined
): string => {
  const path = getPersonaPreferences(document, personaId)?.defaultLandingPage;

  return isLandingPageOption(path) ? path : DEFAULT_LANDING_PAGE;
};

/**
 * The view a page opens in for users of this persona. A stored view the page
 * doesn't offer (e.g. Tree outside Domains) falls back to Table.
 */
export const resolvePersonaViewMode = (
  document: Document | null | undefined,
  personaId: string | undefined,
  page: ViewModePage
): PageViewMode => {
  const view = getPersonaPreferences(document, personaId)?.defaultViewModes?.[
    page
  ];
  const offered = VIEW_MODE_PAGES.find((option) => option.page === page);

  return view && offered?.views.includes(view) ? view : DEFAULT_PAGE_VIEW_MODE;
};
