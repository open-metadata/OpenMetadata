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
import { http, HttpResponse } from 'msw';
import { page } from 'vitest/browser';
import { LabelType, State, TagSource } from '../../../generated/type/tagLabel';
import { cursorPage, isListPage } from '../fixtures/paging';
import { worker } from '../msw';
import { scaled } from '../timeouts';

export const firstRender = { timeout: scaled(60_000) };

export const PERSONAL_TAG = {
  tagFQN: 'PersonalData.Personal',
  name: 'Personal',
  source: TagSource.Classification,
  labelType: LabelType.Manual,
  state: State.Confirmed,
};

export interface Asset {
  name: string;
  displayName: string;
  parent?: { id: string; type: string };
}

export const rowOf = (item: Asset) =>
  page.getByRole('row').filter({ hasText: item.displayName });

export const serveService = <S extends { fullyQualifiedName?: string }>(
  category: string,
  service: S
) =>
  worker.use(
    http.get(`/api/v1/services/${category}/name/:fqn`, () =>
      HttpResponse.json(service)
    )
  );

/**
 * A child-asset list as the server answers it: `include=deleted` returns only the soft-deleted
 * assets, `root=true` drops nested ones, `limit=0` returns only the total. Records the page
 * requests, not the counts.
 */
export const serveAssets = (
  path: string,
  items: Asset[],
  deleted: Asset[] = []
) => {
  const calls: URL[] = [];
  worker.use(
    http.get(path, ({ request }) => {
      const url = new URL(request.url);
      if (isListPage(url)) {
        calls.push(url);
      }
      const served =
        url.searchParams.get('include') === 'deleted' ? deleted : items;
      const listed =
        url.searchParams.get('root') === 'true'
          ? served.filter((item) => !item.parent)
          : served;

      return HttpResponse.json(cursorPage(listed, url));
    })
  );

  return calls;
};
