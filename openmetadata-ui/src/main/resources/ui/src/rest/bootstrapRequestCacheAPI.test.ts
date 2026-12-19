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
import { AxiosError, AxiosResponse, InternalAxiosRequestConfig } from 'axios';
import { SettingType } from '../generated/settings/settings';
import { invalidateBootstrapRequest } from '../utils/BootstrapRequestCache';
import axiosClient from './axiosClient';
import { getVersion } from './miscAPI';
import { getSettingsByType, updateSettingsConfig } from './settingConfigAPI';
import { getLoggedInUser, getUserByName, updateUserDetail } from './userAPI';

jest.mock('../utils/StringUtils', () => ({
  escapeESReservedCharacters: jest.fn((value: string) => value),
  getEncodedFqn: jest.fn((value: string) => value),
}));

interface FakeResponse {
  data?: unknown;
  status?: number;
}

// Answers each request from `respond`; requests still go through the client's real
// interceptors, including the one that invalidates cached reads after a write.
const requests: InternalAxiosRequestConfig[] = [];
let respond: (config: InternalAxiosRequestConfig) => FakeResponse = () => ({});

axiosClient.defaults.adapter = async (config) => {
  requests.push(config);
  const { data = {}, status = 200 } = respond(config);
  const response: AxiosResponse = {
    config,
    data,
    headers: {},
    status,
    statusText: String(status),
  };
  if (status >= 400) {
    throw new AxiosError(
      'Request failed',
      AxiosError.ERR_BAD_RESPONSE,
      config,
      undefined,
      response
    );
  }

  return response;
};

const reads = (url: string) =>
  requests.filter((request) => request.method === 'get' && request.url === url);

describe('bootstrap API request caching', () => {
  beforeEach(() => {
    invalidateBootstrapRequest();
    window.sessionStorage.clear();
    requests.length = 0;
    respond = () => ({});
  });

  it('caches version reads across repeated callers', async () => {
    respond = () => ({ data: { version: '1.2.3' } });

    await expect(getVersion()).resolves.toEqual({ version: '1.2.3' });
    await expect(getVersion()).resolves.toEqual({ version: '1.2.3' });

    expect(reads('/system/version')).toHaveLength(1);
  });

  it('refetches settings after a settings update', async () => {
    let depth = 1;
    respond = (config) => ({
      data:
        config.method === 'get'
          ? { config_value: { upstreamDepth: depth } }
          : {},
    });

    await expect(
      getSettingsByType(SettingType.LineageSettings)
    ).resolves.toEqual({ upstreamDepth: 1 });
    await getSettingsByType(SettingType.LineageSettings);

    expect(reads('/system/settings/lineageSettings')).toHaveLength(1);

    depth = 2;
    await updateSettingsConfig({
      config_type: SettingType.LineageSettings,
      config_value: { upstreamDepth: 2 },
    });

    await expect(
      getSettingsByType(SettingType.LineageSettings)
    ).resolves.toEqual({ upstreamDepth: 2 });
    expect(reads('/system/settings/lineageSettings')).toHaveLength(2);
  });

  it('refetches settings after a failed settings update', async () => {
    respond = (config) =>
      config.method === 'get'
        ? { data: { config_value: { upstreamDepth: 1 } } }
        : { status: 500 };

    await getSettingsByType(SettingType.LineageSettings);

    await expect(
      updateSettingsConfig({
        config_type: SettingType.LineageSettings,
        config_value: {},
      })
    ).rejects.toThrow('Request failed');

    await getSettingsByType(SettingType.LineageSettings);

    expect(reads('/system/settings/lineageSettings')).toHaveLength(2);
  });

  it('keeps cached settings when an unrelated resource is written', async () => {
    respond = () => ({ data: { config_value: {} } });

    await getSettingsByType(SettingType.LineageSettings);
    await axiosClient.put('/tables', {});
    await getSettingsByType(SettingType.LineageSettings);

    expect(reads('/system/settings/lineageSettings')).toHaveLength(1);
  });

  it('caches profile-only user reads until the user is updated', async () => {
    respond = () => ({ data: { id: 'user-id', name: 'harsha', profile: {} } });

    await getUserByName('harsha', { fields: 'profile' });
    await getUserByName('harsha', { fields: 'profile' });

    expect(reads('/users/name/harsha')).toHaveLength(1);
    expect(reads('/users/name/harsha')[0].params).toEqual({
      fields: 'profile',
    });

    await updateUserDetail('user-id', []);
    await getUserByName('harsha', { fields: 'profile' });

    expect(reads('/users/name/harsha')).toHaveLength(2);
  });

  it('does not cache full user or logged-in user validation reads', async () => {
    respond = () => ({ data: { id: 'user-id', name: 'harsha' } });

    await getUserByName('harsha', { fields: 'teams,roles' });
    await getUserByName('harsha', { fields: 'teams,roles' });
    await getLoggedInUser({ fields: 'teams,roles' });
    await getLoggedInUser({ fields: 'teams,roles' });

    expect(reads('/users/name/harsha')).toHaveLength(2);
    expect(reads('/users/loggedInUser')).toHaveLength(2);
  });
});
