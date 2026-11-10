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
import { AxiosError } from 'axios';
import { BusinessProcessLinkChange } from '../../../../generated/api/data/businessProcessLinkChange';
import {
  BusinessProcessLinks,
  ElementLink,
} from '../../../../generated/api/data/businessProcessLinks';
import { patchBusinessProcessLinks } from '../../../../rest/businessProcessAPI';

/** The most adds and removes the server takes together in one link change. */
export const MAX_LINK_CHANGES = 1000;

/**
 * Extra requests one call may spend halving refused parts to find the links the server refuses. One
 * refused link in a full part costs about 20, so this finds a few per call without letting a change
 * the server refuses link by link send thousands of requests.
 */
export const MAX_NARROWING_REQUESTS = 100;

/** The statuses that name a link the server refuses, not a change that failed as a whole. */
const LINK_REFUSALS: ReadonlySet<number> = new Set([400, 403]);

type Named = { kind: 'add' | 'remove'; link: ElementLink };

const namedLinks = ({
  add = [],
  remove = [],
}: BusinessProcessLinkChange): Named[] => [
  ...remove.map((link) => ({ kind: 'remove' as const, link })),
  ...add.map((link) => ({ kind: 'add' as const, link })),
];

const changeOf = (named: Named[]): BusinessProcessLinkChange => {
  const change: BusinessProcessLinkChange = {};
  named.forEach(({ kind, link }) => (change[kind] ??= []).push(link));

  return change;
};

const cut = (named: Named[], size: number) =>
  Array.from({ length: Math.ceil(named.length / size) }, (_, i) =>
    changeOf(named.slice(i * size, (i + 1) * size))
  );

/** `change` cut into changes of at most {@link MAX_LINK_CHANGES} links each, removals first. */
export const splitLinkChange = (
  change: BusinessProcessLinkChange
): BusinessProcessLinkChange[] => cut(namedLinks(change), MAX_LINK_CHANGES);

interface LinkChangeOptions {
  /** each response in turn: the draft's links once that request is stored */
  onStored?: (links: BusinessProcessLinks) => void;
  /**
   * with it, a part refused with 400 or 403 is halved and sent again, within
   * {@link MAX_NARROWING_REQUESTS}, and the parts still refused are passed here; any other failure
   * stops the sending and passes that part and every later one here; without it, a failed part
   * rejects and no later part is sent
   */
  onRefused?: (part: BusinessProcessLinkChange) => void;
}

/** Sends `change` as requests of at most {@link MAX_LINK_CHANGES} links, one after another. */
export const patchBusinessProcessLinksInParts = async (
  id: string,
  change: BusinessProcessLinkChange,
  { onStored, onRefused }: LinkChangeOptions
) => {
  const pending = splitLinkChange(change);
  let budget = MAX_NARROWING_REQUESTS;
  for (let part = pending.shift(); part; part = pending.shift()) {
    try {
      // eslint-disable-next-line openmetadata-imports/no-api-calls-in-iteration -- server caps a change
      const stored = await patchBusinessProcessLinks(id, part);
      onStored?.(stored);
    } catch (error) {
      if (!onRefused) {
        throw error;
      }
      const status = (error as AxiosError).response?.status ?? 0;
      const named = namedLinks(part);
      if (!LINK_REFUSALS.has(status)) {
        [part, ...pending].forEach(onRefused);

        return;
      }
      if (named.length > 1 && budget >= 2) {
        budget -= 2;
        pending.unshift(...cut(named, Math.ceil(named.length / 2)));
      } else {
        onRefused(part);
      }
    }
  }
};
