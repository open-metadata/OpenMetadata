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
import { useCallback, useEffect, useRef } from 'react';

/**
 * Returns a function that starts a request and hands back an `isLatest`
 * check. A response may update state only while its check is true, so a slow
 * older request cannot overwrite a newer one, or update an unmounted component.
 */
export const useLatestRequest = () => {
  const latestId = useRef(0);

  useEffect(
    () => () => {
      latestId.current += 1;
    },
    []
  );

  return useCallback(() => {
    const requestId = ++latestId.current;

    return () => requestId === latestId.current;
  }, []);
};
