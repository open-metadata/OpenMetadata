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
import { useMemo, useRef } from 'react';

const createHost = (id: string) => {
  const host = document.createElement('div');
  host.dataset.review = id;

  return host;
};

/**
 * An element for each suggested block. The editor puts it in the text and React fills it, so it
 * stays the same one for as long as the suggestion is open.
 */
export const useBlockHosts = (
  ids: string[]
): ReadonlyMap<string, HTMLElement> => {
  const hostsRef = useRef<ReadonlyMap<string, HTMLElement>>(new Map());
  const key = ids.join(' ');

  return useMemo(() => {
    hostsRef.current = new Map(
      ids.map((id) => [id, hostsRef.current.get(id) ?? createHost(id)])
    );

    return hostsRef.current;
    // `key` holds the ids.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [key]);
};
