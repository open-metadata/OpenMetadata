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
import { InternalAxiosRequestConfig } from 'axios';

export const JSON_PATCH_MEDIA_TYPE = 'application/json-patch+json';

/**
 * Entity PATCH endpoints take an RFC 6902 document, so a PATCH defaults to that media type. A
 * caller that names its own Content-Type keeps it: some PATCH endpoints take a plain JSON body and
 * answer 415 to a json-patch one. axios puts a Content-Type key with no value on every request,
 * so a caller named one only when it has a value.
 */
export const withJsonPatchContentType = (
  config: InternalAxiosRequestConfig
): InternalAxiosRequestConfig => {
  if (
    config.method?.toLowerCase() === 'patch' &&
    !config.headers.hasContentType()
  ) {
    config.headers.setContentType(JSON_PATCH_MEDIA_TYPE);
  }

  return config;
};
