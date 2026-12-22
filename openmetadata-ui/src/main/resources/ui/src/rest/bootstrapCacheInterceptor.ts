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
import { AxiosError, AxiosInstance, InternalAxiosRequestConfig } from 'axios';
import { invalidateBootstrapRequest } from '../utils/BootstrapRequestCache';

const READ_METHODS = new Set(['get', 'head', 'options']);

// Cache-key prefix dropped by any write under each API path prefix.
const INVALIDATED_BY_PATH: ReadonlyArray<[string, string]> = [
  ['system/', 'system:'],
  ['users', 'users:'],
];

const apiPath = (url = '') =>
  url.replace(/^.*\/api\/v1\//, '').replace(/^\//, '');

const invalidateAfterWrite = (config?: InternalAxiosRequestConfig) => {
  const method = (config?.method ?? 'get').toLowerCase();
  if (config && !READ_METHODS.has(method)) {
    const path = apiPath(config.url);
    INVALIDATED_BY_PATH.filter(([pathPrefix]) =>
      path.startsWith(pathPrefix)
    ).forEach(([, keyPrefix]) => invalidateBootstrapRequest(keyPrefix));
  }
};

/**
 * Settings, system config and user profiles are cached by BootstrapRequestCache. Any write to
 * those resources drops the cached reads, on success and on failure alike (a failed write may
 * still have been applied), before the caller sees the response. Doing it here, rather than in
 * each REST function, also covers writers added later.
 */
export const attachBootstrapCacheInvalidation = (client: AxiosInstance) => {
  client.interceptors.response.use(
    (response) => {
      invalidateAfterWrite(response.config);

      return response;
    },
    (error: AxiosError) => {
      invalidateAfterWrite(error.config);

      return Promise.reject(error);
    }
  );
};
