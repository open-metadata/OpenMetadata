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

import { AxiosError, HttpStatusCode } from 'axios';
import { get, isArray, isObject, isString, transform } from 'lodash';
import { SearchIndex } from '../enums/search.enum';
import { DataProduct } from '../generated/entity/domains/dataProduct';
import { Domain } from '../generated/entity/domains/domain';
import { Team } from '../generated/entity/teams/team';
import { User } from '../generated/entity/teams/user';
import { SearchResponse } from '../interface/search.interface';

export const formatUsersResponse = (
  hits: SearchResponse<SearchIndex.USER>['hits']['hits']
): User[] => {
  return hits.map((d) => {
    return {
      name: d._source.name,
      displayName: d._source.displayName,
      fullyQualifiedName: d._source.fullyQualifiedName,
      email: d._source.email,
      type: d._source.entityType,
      id: d._source.id,
      teams: d._source.teams,
      roles: d._source.roles,
      isAdmin: d._source.isAdmin,
      href: d._source.href,
      isBot: d._source.isBot,
    };
  });
};

export const formatTeamsResponse = (
  hits: SearchResponse<SearchIndex.TEAM>['hits']['hits']
): Team[] => {
  return hits.map((d) => {
    return {
      name: d._source.name,
      displayName: d._source.displayName,
      fullyQualifiedName: d._source.fullyQualifiedName,
      type: d._source.entityType,
      id: d._source.id,
      isJoinable: d._source.isJoinable,
      teamType: d._source.teamType,
      href: d._source.href,
    };
  });
};

export const formatDomainsResponse = (
  hits: SearchResponse<SearchIndex.DOMAIN>['hits']['hits']
): Domain[] => {
  return hits.map((d) => {
    return {
      name: d._source.name,
      displayName: d._source.displayName,
      description: d._source.description,
      fullyQualifiedName: d._source.fullyQualifiedName,
      type: d._source.entityType,
      id: d._source.id,
      href: d._source.href,
      domainType: d._source.domainType,
      experts: d._source.experts,
      parent: d._source.parent,
      owners: d._source.owners,
    };
  });
};

export const formatDataProductResponse = (
  hits: SearchResponse<SearchIndex.DATA_PRODUCT>['hits']['hits']
): DataProduct[] => {
  return hits.map((d) => {
    return {
      name: d._source.name,
      displayName: d._source.displayName ?? '',
      description: d._source.description ?? '',
      fullyQualifiedName: d._source.fullyQualifiedName,
      type: d._source.entityType,
      id: d._source.id,
      href: d._source.href,
      domains: d._source.domains,
      experts: d._source.experts,
      owners: d._source.owners,
    };
  });
};

export const isBlobLikeResponse = (value: unknown): value is Blob => {
  if (value instanceof Blob) {
    return true;
  }

  const isObjectValue = Boolean(value) && typeof value === 'object';
  const hasBlobReaders =
    value &&
    typeof (value as Blob).text === 'function' &&
    typeof (value as Blob).slice === 'function';
  const hasBlobMeta =
    value &&
    typeof (value as Blob).size === 'number' &&
    typeof (value as Blob).type === 'string';

  return Boolean(isObjectValue && hasBlobReaders && hasBlobMeta);
};

export const parseExportErrorMessage = async (
  error: AxiosError<Blob | { message?: string }>,
  fallback: string
): Promise<string> => {
  const responseData = error.response?.data;

  if (isBlobLikeResponse(responseData)) {
    const text = await responseData.text();
    try {
      const json = JSON.parse(text) as { message?: string };

      return json?.message ?? (text || fallback);
    } catch {
      return text || fallback;
    }
  }

  if (isString(responseData)) {
    return responseData || fallback;
  }

  return responseData?.message ?? fallback;
};

export const omitDeep = <T>(
  obj: T,
  predicate: (value: unknown, key: string | number | symbol) => boolean
): T => {
  return transform(obj as object, function (result, value, key) {
    const transformedValue = isObject(value)
      ? omitDeep(value, predicate)
      : value;
    const doOmit = predicate(transformedValue, key);
    if (!doOmit) {
      if (isArray(obj) && isArray(result)) {
        result.push(transformedValue);
      } else {
        (result as Record<string | number | symbol, unknown>)[key] =
          transformedValue;
      }
    }
  });
};

export const getIsErrorMatch = (error: AxiosError, key: string): boolean => {
  let errorMessage = '';

  if (error) {
    errorMessage = get(error, 'response.data.message', '');
    if (!errorMessage) {
      // if error text is undefined or null or empty, try responseMessage in data
      errorMessage = get(error, 'response.data.responseMessage', '');
    }
    if (!errorMessage) {
      errorMessage = get(error, 'response.data', '') as string;
      errorMessage = typeof errorMessage === 'string' ? errorMessage : '';
    }
  }

  return errorMessage.includes(key);
};

/** A 4xx (no permission, not found, bad input): sending it again fails the same way. */
export const isClientError = (error: unknown): boolean => {
  const status = (error as AxiosError | undefined)?.response?.status;

  return status !== undefined && status >= 400 && status < 500;
};

/** It does not exist or is closed to the person, as opposed to a request that failed. */
export const isMissingOrClosed = (error: unknown): boolean =>
  [HttpStatusCode.Forbidden, HttpStatusCode.NotFound].includes(
    (error as AxiosError | undefined)?.response?.status ?? 0
  );

/** The request itself failed, so asking again can help. */
export const isLoadFailure = (error: unknown): boolean =>
  Boolean(error) && !isMissingOrClosed(error);
