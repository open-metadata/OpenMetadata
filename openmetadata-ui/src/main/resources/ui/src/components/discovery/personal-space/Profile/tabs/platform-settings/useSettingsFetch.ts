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
import { useCallback, useEffect, useRef, useState } from 'react';
import { showErrorToast } from '../../../../../../utils/ToastUtils';

/**
 * Loads a settings payload on mount; `reload` re-fetches. A failure is toasted
 * and sets `isFetchFailed`: render an error instead of the form then, because
 * saving its defaults would replace the stored setting. `data` alone cannot
 * tell the two apart, as a setting with nothing stored also loads `undefined`.
 */
export const useSettingsFetch = <T>(fetcher: () => Promise<T>) => {
  const [data, setData] = useState<T>();
  const [isLoading, setIsLoading] = useState(true);
  const [isFetchFailed, setIsFetchFailed] = useState(false);
  const fetcherRef = useRef(fetcher);
  fetcherRef.current = fetcher;

  const reload = useCallback(async () => {
    setIsLoading(true);
    setIsFetchFailed(false);
    try {
      setData(await fetcherRef.current());
    } catch (error) {
      // What was loaded before may be out of date, e.g. after a delete.
      setData(undefined);
      setIsFetchFailed(true);
      showErrorToast(error as AxiosError);
    } finally {
      setIsLoading(false);
    }
  }, []);

  // Once per mount. StrictMode runs this effect twice in development; a second
  // fetch resolving after the user starts typing would let forms that reset
  // on new data overwrite their edits.
  const hasLoadedRef = useRef(false);
  useEffect(() => {
    if (hasLoadedRef.current) {
      return;
    }
    hasLoadedRef.current = true;
    void reload();
  }, [reload]);

  return { data, isLoading, isFetchFailed, reload };
};
