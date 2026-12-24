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
import { AxiosResponse } from 'axios';
import { Operation } from 'fast-json-patch';
import {
  PolicyEnforcement,
  RbacPreferences,
} from '../generated/configuration/rbacPreferences';
import axiosClient from './axiosClient';

const RBAC_PREFERENCES_PATH = '/rbac/preferences';
const JSON_PATCH_CONTENT_TYPE = 'application/json-patch+json';

/** A surface whose roles-and-policies enforcement is switched in RBAC preferences. */
export type PolicyEnforcementSurface = keyof PolicyEnforcement;

export const getRbacPreferences = async (): Promise<RbacPreferences> => {
  const response = await axiosClient.get<RbacPreferences>(
    RBAC_PREFERENCES_PATH
  );

  return response.data;
};

/** Switches one surface, leaving the others as they are stored. */
export const setPolicyEnforcement = async (
  surface: PolicyEnforcementSurface,
  enabled: boolean
): Promise<RbacPreferences> => {
  const response = await axiosClient.patch<
    Operation[],
    AxiosResponse<RbacPreferences>
  >(
    RBAC_PREFERENCES_PATH,
    [
      {
        op: 'replace',
        path: `/policyEnforcement/${surface}/enabled`,
        value: enabled,
      },
    ],
    { headers: { 'Content-Type': JSON_PATCH_CONTENT_TYPE } }
  );

  return response.data;
};
