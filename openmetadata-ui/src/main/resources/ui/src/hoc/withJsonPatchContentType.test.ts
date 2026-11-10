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
import { AxiosHeaders, InternalAxiosRequestConfig } from 'axios';
import { withJsonPatchContentType } from './withJsonPatchContentType';

const configOf = (
  method: string,
  headers: Record<string, string> = {}
): InternalAxiosRequestConfig =>
  ({
    method,
    headers: new AxiosHeaders(headers),
  } as InternalAxiosRequestConfig);

describe('withJsonPatchContentType', () => {
  it('defaults a PATCH without a Content-Type to json-patch', () => {
    const result = withJsonPatchContentType(configOf('patch'));

    expect(result.headers.get('Content-Type')).toBe(
      'application/json-patch+json'
    );
  });

  it('keeps the Content-Type a PATCH caller named', () => {
    const result = withJsonPatchContentType(
      configOf('patch', { 'Content-type': 'application/json' })
    );

    expect(result.headers.get('Content-Type')).toBe('application/json');
  });

  it('leaves other methods alone', () => {
    const result = withJsonPatchContentType(configOf('post'));

    expect(result.headers.get('Content-Type')).toBeUndefined();
  });
});
