/*
 *  Copyright 2022 Collate.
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

import { AxiosResponse } from 'axios';
import { Operation } from 'fast-json-patch';

import { PagingResponse, RestoreRequestType } from 'Models';
import {
  AuthenticationMechanism,
  CreateUser,
} from '../generated/api/teams/createUser';
import { UserPreferences } from '../generated/api/teams/userPreferences';
import { PersonalAccessToken } from '../generated/auth/personalAccessToken';
import { JWTTokenExpiry, User } from '../generated/entity/teams/user';
import { Include } from '../generated/type/include';
import { ListParams } from '../interface/API.interface';
import { getCachedBootstrapRequest } from '../utils/BootstrapRequestCache';
import { getEncodedFqn } from '../utils/StringUtils';
import APIClient from './axiosClient';

export interface UsersQueryParams {
  fields?: string;
  team?: string;
  limit?: number;
  before?: string;
  after?: string;
  isAdmin?: boolean;
  isBot?: boolean;
  include?: Include;
}

export interface OnlineUsersQueryParams {
  timeWindow?: number;
  fields?: string;
  limit?: number;
  before?: string;
  after?: string;
}

export const getUsers = async (params: UsersQueryParams) => {
  const response = await APIClient.get<PagingResponse<User[]>>('/users', {
    params,
  });

  return response.data;
};

export const getOnlineUsers = async (params: OnlineUsersQueryParams) => {
  const response = await APIClient.get<PagingResponse<User[]>>(
    '/users/online',
    {
      params,
    }
  );

  return response.data;
};

export const updateUserDetail = async (id: string, data: Operation[]) => {
  const response = await APIClient.patch<Operation[], AxiosResponse<User>>(
    `/users/${id}`,
    data
  );

  return response.data;
};

const fetchUserByName = async (
  name: string,
  params?: ListParams,
  signal?: AbortSignal
) => {
  const response = await APIClient.get<User>(
    `/users/name/${getEncodedFqn(name)}`,
    { params, signal }
  );

  return response.data;
};

const isProfileOnlyRead = (params?: ListParams) =>
  params !== undefined &&
  Object.keys(params).length === 1 &&
  params.fields === 'profile';

/**
 * Avatars ask for `fields=profile` once per rendered user, so those reads are cached; any
 * other field set carries teams, roles or ownership that callers must see fresh.
 */
export const getUserByName = (name: string, params?: ListParams) =>
  isProfileOnlyRead(params)
    ? getCachedBootstrapRequest(`users:name:${name}:profile`, (signal) =>
        fetchUserByName(name, params, signal)
      )
    : fetchUserByName(name, params);

export const getUserById = async (id: string, params?: ListParams) => {
  const response = await APIClient.get<User>(`/users/${id}`, { params });

  return response.data;
};

export const getLoggedInUser = async (params?: ListParams) => {
  const response = await APIClient.get<User>('/users/loggedInUser', { params });

  return response.data;
};

/**
 * Per-user UI preferences list (e.g. the boot-time `appMode` preference).
 * Backed by a lightweight side table, not the `User` entity. Each entry is a
 * typed discriminated union `{ type, config }` — see
 * `hooks/currentUserStore/useCurrentUserStore.ts` for the debounced write
 * path that calls `putUserPreference` / `deleteUserPreference`.
 */
export const getUserPreferences = async (userId: string) => {
  const response = await APIClient.get<UserPreferences>(
    `/users/${userId}/preferences`
  );

  return response.data;
};

/**
 * Creates or replaces the preference entry of the given `type`. `config` is
 * the type-specific shape (e.g. `{ value: 'ai' }` for `appMode`) — see
 * `api/teams/preferences/*.json`.
 */
export const putUserPreference = async (
  userId: string,
  type: string,
  config: unknown
) => {
  const response = await APIClient.put<UserPreferences>(
    `/users/${userId}/preferences/${type}`,
    { type, config }
  );

  return response.data;
};

/** Removes the preference entry of the given `type`, if present. */
export const deleteUserPreference = async (userId: string, type: string) => {
  const response = await APIClient.delete<UserPreferences>(
    `/users/${userId}/preferences/${type}`
  );

  return response.data;
};

export const createUser = async (userDetails: CreateUser) => {
  const response = await APIClient.post<CreateUser, AxiosResponse<User>>(
    `/users`,
    userDetails
  );

  return response.data;
};

export const restoreUser = async (id: string) => {
  const response = await APIClient.put<RestoreRequestType, AxiosResponse<User>>(
    `/users/restore`,
    { id }
  );

  return response.data;
};

export const revokeUserToken = async (id: string) => {
  const response = await APIClient.put<{ id: string }, AxiosResponse<User>>(
    '/users/revokeToken',
    { id }
  );

  return response.data;
};

/**
 * Request interface for generating user JWT tokens via POST /users/generateToken.
 * Note: While the JSON schema has `id` as optional for backward compatibility with
 * the PUT endpoint, the POST endpoint requires the `id` field.
 */
export interface GenerateTokenRequest {
  id: string;
  JWTTokenExpiry: JWTTokenExpiry;
}

export const generateUserToken = async (request: GenerateTokenRequest) => {
  const response = await APIClient.post<
    GenerateTokenRequest,
    AxiosResponse<AuthenticationMechanism['config']>
  >('/users/generateToken', request);

  return response.data;
};

export const getAuthMechanismForBotUser = async (botId: string) => {
  const response = await APIClient.get<AuthenticationMechanism>(
    `/users/auth-mechanism/${botId}`
  );

  return response.data;
};

export const createUserWithPut = async (userDetails: CreateUser) => {
  const response = await APIClient.put<CreateUser, AxiosResponse<User>>(
    `/users`,
    userDetails
  );

  return response.data;
};

export const getUserAccessToken = async () => {
  const response = await APIClient.get<{
    data: PersonalAccessToken[];
  }>('/users/security/token');

  return response.data.data;
};

export const updateUserAccessToken = async ({
  JWTTokenExpiry,
  tokenName,
}: {
  JWTTokenExpiry?: string;
  tokenName?: string;
}) => {
  const response = await APIClient.put<
    {
      JWTTokenExpiry?: string;
      tokenName?: string;
    },
    AxiosResponse<PersonalAccessToken>
  >(`/users/security/token`, {
    JWTTokenExpiry,
    tokenName,
  });

  return response.data;
};

export const revokeAccessToken = async (params: string) => {
  const response = await APIClient.put<PersonalAccessToken[]>(
    '/users/security/token/revoke?' + params
  );

  return response.data;
};
