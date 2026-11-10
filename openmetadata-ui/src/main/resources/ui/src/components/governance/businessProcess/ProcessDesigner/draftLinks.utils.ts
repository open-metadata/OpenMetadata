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
import { BusinessProcessLinkChange } from '../../../../generated/api/data/businessProcessLinkChange';
import { BusinessProcessLinks } from '../../../../generated/api/data/businessProcessLinks';
import { patchBusinessProcessLinks } from '../../../../rest/businessProcessAPI';

/** The most adds and removes the server takes together in one link change. */
export const MAX_LINK_CHANGES = 1000;

/** `change` cut into changes of at most {@link MAX_LINK_CHANGES} links each, removals first. */
export const splitLinkChange = ({
  add = [],
  remove = [],
}: BusinessProcessLinkChange): BusinessProcessLinkChange[] => {
  const named = [
    ...remove.map((link) => ({ kind: 'remove' as const, link })),
    ...add.map((link) => ({ kind: 'add' as const, link })),
  ];
  const parts: BusinessProcessLinkChange[] = [];
  for (let start = 0; start < named.length; start += MAX_LINK_CHANGES) {
    const part: BusinessProcessLinkChange = {};
    named
      .slice(start, start + MAX_LINK_CHANGES)
      .forEach(({ kind, link }) => (part[kind] ??= []).push(link));
    parts.push(part);
  }

  return parts;
};

interface LinkChangeOptions {
  /** each response in turn: the draft's links once that request is stored */
  onStored?: (links: BusinessProcessLinks) => void;
  /**
   * with it, each part the server refuses is passed here and the later parts are still sent;
   * without it, a refused part rejects and no later part is sent
   */
  onRefused?: (part: BusinessProcessLinkChange) => void;
}

/** Sends `change` as requests of at most {@link MAX_LINK_CHANGES} links, one after another. */
export const patchBusinessProcessLinksInParts = async (
  id: string,
  change: BusinessProcessLinkChange,
  { onStored, onRefused }: LinkChangeOptions
) => {
  for (const part of splitLinkChange(change)) {
    try {
      // eslint-disable-next-line openmetadata-imports/no-api-calls-in-iteration -- server caps a change
      const stored = await patchBusinessProcessLinks(id, part);
      onStored?.(stored);
    } catch (error) {
      if (!onRefused) {
        throw error;
      }
      onRefused(part);
    }
  }
};
