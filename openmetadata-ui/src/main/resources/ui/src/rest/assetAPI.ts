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
import axios, { AxiosError, AxiosResponse } from 'axios';
import { Operation } from 'fast-json-patch';
import { PagingResponse } from 'Models';
import {
  CONTEXT_FILE_FIELDS,
  FOLDER_PAGE_SIZE,
} from '../constants/ContextCenter.constants';
import { SearchIndex } from '../enums/search.enum';
import { ContextFilePassages } from '../generated/api/data/contextFilePassages';
import { ImportedArticle } from '../generated/api/data/importedArticle';
import { Asset, AssetType } from '../generated/attachments/asset';
import { ContextFile } from '../generated/entity/data/contextFile';
import { Folder } from '../generated/entity/data/folder';
import { EntityReference } from '../generated/entity/type';
import { BulkOperationResult } from '../generated/type/bulkOperationResult';
import { Include } from '../generated/type/include';
import { ListParams } from '../interface/API.interface';
import { getEncodedFqn } from '../utils/StringUtils';
import APIClient from './axiosClient';
import { postAggregateFieldOptions } from './miscAPI';
import { searchQuery } from './searchAPI';

export interface CreateFolderRequest {
  name: string;
  displayName?: string;
}

type ErrorMessageResponse = {
  message?: string;
};

const isErrorMessageResponse = (
  value: unknown
): value is ErrorMessageResponse =>
  typeof value === 'object' &&
  value !== null &&
  'message' in value &&
  typeof (value as ErrorMessageResponse).message === 'string';

const getBlobErrorMessage = async (
  blob: Blob,
  fallbackMessage: string
): Promise<string> => {
  const text = await blob.text();

  if (!text) {
    return fallbackMessage;
  }

  try {
    const parsed = JSON.parse(text) as unknown;

    return isErrorMessageResponse(parsed) && parsed.message
      ? parsed.message
      : text;
  } catch {
    return text;
  }
};

const normalizeBlobError = async (error: unknown): Promise<never> => {
  if (axios.isAxiosError<Blob, { ids: string[] }>(error) && error.response) {
    const { data } = error.response;

    if (data instanceof Blob) {
      const message = await getBlobErrorMessage(data, error.message);

      throw new AxiosError<{ message: string }, { ids: string[] }>(
        message,
        error.code,
        error.config,
        error.request,
        { ...error.response, data: { message } }
      );
    }
  }

  throw error;
};

export const createFolder = async (
  data: CreateFolderRequest
): Promise<Folder> => {
  const response = await APIClient.post<Folder>(
    '/contextCenter/drive/folders',
    data
  );

  return response.data;
};

export type ListFoldersParams = ListParams & {
  /** Only the folders directly inside this folder. */
  parentId?: string;
  /** Only the folders that sit at the top level. */
  root?: boolean;
};

export const listFolders = async (
  params: ListFoldersParams = {}
): Promise<PagingResponse<Folder[]>> => {
  const response = await APIClient.get<PagingResponse<Folder[]>>(
    '/contextCenter/drive/folders',
    { params: { fields: 'childrenCount', limit: FOLDER_PAGE_SIZE, ...params } }
  );

  return response.data;
};

export const getFolderById = async (id: string): Promise<Folder> => {
  const response = await APIClient.get<Folder>(
    `/contextCenter/drive/folders/${id}`
  );

  return response.data;
};

export const deleteFolder = async (
  id: string,
  hardDelete = false
): Promise<void> => {
  await APIClient.delete(`/contextCenter/drive/folders/${id}`, {
    params: { hardDelete },
  });
};

type ListContextFilesParams = ListParams & {
  folderId?: string;
  assetId?: string;
  /** Only files linked to this data asset. */
  relatedEntityId?: string;
};

export const listContextFiles = async (params: ListContextFilesParams = {}) => {
  const response = await APIClient.get<PagingResponse<ContextFile[]>>(
    '/contextCenter/drive/files',
    {
      params: {
        fields: CONTEXT_FILE_FIELDS,
        limit: 100,
        orderBy: 'DESC',
        ...params,
      },
    }
  );

  return response.data;
};

export const getContextFileById = async (
  id: string,
  include?: Include
): Promise<ContextFile> => {
  const response = await APIClient.get<ContextFile>(
    `/contextCenter/drive/files/${id}`,
    { params: { fields: CONTEXT_FILE_FIELDS, include } }
  );

  return response.data;
};

/** The text agents read from a file; empty until the file has been processed. */
export const getContextFileText = async (id: string): Promise<string> => {
  const response = await APIClient.get<string>(
    `/contextCenter/drive/files/${id}/text`,
    // Axios parses any body that looks like JSON; a .json file's text must stay text.
    { responseType: 'text', transformResponse: (body: string) => body }
  );

  return response.data;
};

/** The words and structure of a Word file, as HTML that is not safe to show yet. */
export const readDriveWordDocument = async (
  id: string
): Promise<ImportedArticle> => {
  const response = await APIClient.get<ImportedArticle>(
    `/contextCenter/drive/files/${id}/wordDocument`,
    { params: { include: Include.All } }
  );

  return response.data;
};

/** The passages of a file's text closest in meaning to `query`, best first. */
export const searchContextFilePassages = async (
  id: string,
  query: string,
  limit: number
): Promise<ContextFilePassages> => {
  const response = await APIClient.get<ContextFilePassages>(
    `/contextCenter/drive/files/${id}/passages`,
    { params: { q: query, limit } }
  );

  return response.data;
};

export const getContextFileByFqn = async (
  fqn: string,
  params?: ListParams
): Promise<ContextFile> => {
  const response = await APIClient.get<ContextFile>(
    `/contextCenter/drive/files/name/${getEncodedFqn(fqn)}`,
    { params: { fields: CONTEXT_FILE_FIELDS, ...params } }
  );

  return response.data;
};

/**
 * The active Documents filters, applied by the search server: the quick-filter clauses and the free
 * text. Undefined means unfiltered, which reads folders over the REST list.
 */
export interface DocumentFileFilter {
  queryFilter?: { query: { bool: { must?: unknown[] } } };
  searchText?: string;
}

// One aggregation call counts matches in at most this many folders; at the cap the tree shows every
// folder instead (ADR:2026-12-07-the-filtered-documents-tree-counts-up-to-1000-folders).
export const FOLDER_MATCH_AGGREGATION_SIZE = 1000;

/** How many files each folder holds that match the filter, and how many match in all. */
export const getFolderMatchCounts = async (filter: DocumentFileFilter) => {
  const response = await postAggregateFieldOptions({
    index: SearchIndex.DRIVE_FILE,
    fieldName: 'folder.id',
    fieldValue: '',
    // The server cannot build an aggregation from an empty query, so search text alone sends none.
    ...(filter.queryFilter
      ? { query: JSON.stringify(filter.queryFilter) }
      : {}),
    size: FOLDER_MATCH_AGGREGATION_SIZE,
    ...(filter.searchText ? { queryText: filter.searchText } : {}),
  });
  const buckets: { key: string; doc_count: number }[] =
    response.data.aggregations?.['sterms#folder.id']?.buckets ?? [];

  return {
    counts: new Map(buckets.map((bucket) => [bucket.key, bucket.doc_count])),
    total: response.data.hits?.total?.value ?? 0,
    // More folders may hold matches than one call returns, so the counts are not the whole tree.
    isTruncated: buckets.length >= FOLDER_MATCH_AGGREGATION_SIZE,
  };
};

/**
 * One page of a folder's files: the REST list when unfiltered, the search server when filtered.
 * `after` is the REST cursor, or the next page number on the search path.
 */
export const listFolderFiles = async (
  folderId: string,
  limit: number,
  filter?: DocumentFileFilter,
  after?: string
): Promise<{ data: ContextFile[]; after?: string }> => {
  if (!filter) {
    const response = await listContextFiles({ folderId, limit, after });

    return { data: response.data, after: response.paging.after };
  }
  const pageNumber = Number(after ?? 1);
  const response = await searchQuery({
    query: filter.searchText ?? '',
    pageNumber,
    pageSize: limit,
    searchIndex: SearchIndex.DRIVE_FILE,
    sortField: 'updatedAt',
    sortOrder: 'desc',
    queryFilter: {
      query: {
        bool: {
          must: [
            ...(filter.queryFilter?.query.bool.must ?? []),
            { term: { 'folder.id': folderId } },
          ],
        },
      },
    },
  });
  const files = response.hits.hits.map(
    (hit) => hit._source as unknown as ContextFile
  );
  const hasMore = pageNumber * limit < (response.hits.total?.value ?? 0);

  return { data: files, after: hasMore ? String(pageNumber + 1) : undefined };
};

/** Links data assets to a file, as an asset page does; already linked assets are left as they are. */
export const addContextFileRelatedEntities = async (
  id: string,
  entities: EntityReference[]
): Promise<ContextFile> => {
  const response = await APIClient.put<
    EntityReference[],
    AxiosResponse<ContextFile>
  >(`/contextCenter/drive/files/${id}/relatedEntities`, entities);

  return response.data;
};

export const removeContextFileRelatedEntities = async (
  id: string,
  entities: EntityReference[]
): Promise<ContextFile> => {
  const response = await APIClient.delete<ContextFile>(
    `/contextCenter/drive/files/${id}/relatedEntities`,
    { data: entities }
  );

  return response.data;
};

/** Extracts or retries a file's memories; the file it returns is what the Documents list reads. */
export const extractFileMemories = async (id: string): Promise<ContextFile> => {
  const response = await APIClient.post<ContextFile>(
    `/contextCenter/drive/files/${id}/extract`
  );

  return response.data;
};

export const updateContextFile = async (
  id: string,
  patch: Operation[]
): Promise<ContextFile> => {
  const response = await APIClient.patch<
    Operation[],
    AxiosResponse<ContextFile>
  >(`/contextCenter/drive/files/${id}`, patch, {
    headers: { 'Content-type': 'application/json-patch+json' },
  });

  return response.data;
};

export const moveFileToFolder = async (
  driveFileId: string,
  folderId: string
): Promise<void> => {
  await APIClient.put(`/contextCenter/drive/files/${driveFileId}/move`, {
    folder: { id: folderId, type: 'folder' },
  });
};

export const bulkMoveFilesToFolder = async (
  ids: string[],
  folderId: string
): Promise<BulkOperationResult> => {
  const response = await APIClient.put<
    { ids: string[]; folder: { id: string; type: string } },
    AxiosResponse<BulkOperationResult>
  >('/contextCenter/drive/files/bulk/move', {
    ids,
    folder: { id: folderId, type: 'folder' },
  });

  return response.data;
};

export const moveFileToRoot = async (driveFileId: string): Promise<void> => {
  await APIClient.put(`/contextCenter/drive/files/${driveFileId}/move`, {});
};

export const uploadDriveFile = async (
  file: File,
  folderFqn?: string,
  domainFqn?: string
): Promise<ContextFile> => {
  const formData = new FormData();
  formData.append('file', file);

  if (folderFqn) {
    formData.append('folder', folderFqn);
  }

  if (domainFqn) {
    formData.append('domain', domainFqn);
  }

  const response = await APIClient.post<FormData, AxiosResponse<ContextFile>>(
    '/contextCenter/drive/files/upload',
    formData
  );

  return response.data;
};

export const uploadAsset = async (
  file: File,
  entityLink: string,
  assetType: AssetType = AssetType.External
): Promise<Asset> => {
  const formData = new FormData();
  formData.append('file', file);
  formData.append('entityLink', entityLink);
  formData.append('assetType', assetType);

  const response = await APIClient.post<FormData, AxiosResponse<Asset>>(
    '/attachments/upload',
    formData
  );

  return response.data;
};

export const listAssetsByFqn = async (
  fqn: string,
  assetType: AssetType = AssetType.External,
  params?: ListParams
) => {
  const response = await APIClient.get<Asset[]>(
    `/attachments/fqn/${encodeURIComponent(fqn)}/${assetType}`,
    { params }
  );

  return response.data;
};

export const deleteDriveFile = async (
  id: string,
  hardDelete = false
): Promise<void> => {
  await APIClient.delete(`/contextCenter/drive/files/${id}`, {
    params: { hardDelete },
  });
};

export const bulkDeleteDriveFiles = async (
  ids: string[],
  hardDelete = false
): Promise<BulkOperationResult> => {
  const response = await APIClient.post<
    { ids: string[]; hardDelete: boolean },
    AxiosResponse<BulkOperationResult>
  >('/contextCenter/drive/files/bulk/delete', { ids, hardDelete });

  return response.data;
};

export type ListArchivedContextFilesParams = ListParams & {
  updatedBy?: string;
};

export const listArchivedContextFiles = async (
  params: ListArchivedContextFilesParams = {}
): Promise<PagingResponse<ContextFile[]>> => {
  const response = await APIClient.get<PagingResponse<ContextFile[]>>(
    '/contextCenter/drive/files',
    { params: { include: 'deleted', orderBy: 'DESC', ...params } }
  );

  return response.data;
};

export const restoreDriveFile = async (id: string): Promise<ContextFile> => {
  const response = await APIClient.put<
    { id: string },
    AxiosResponse<ContextFile>
  >('/contextCenter/drive/files/restore', { id });

  return response.data;
};

export const downloadDriveFile = async (
  id: string,
  signal?: AbortSignal
): Promise<Blob> => {
  try {
    const response = await APIClient.get<Blob>(
      `/contextCenter/drive/files/${id}/download`,
      { params: { redirect: false }, responseType: 'blob', signal }
    );

    return response.data;
  } catch (error) {
    return normalizeBlobError(error);
  }
};

export const downloadDriveFiles = async (ids: string[]): Promise<Blob> => {
  try {
    const response = await APIClient.post<
      { ids: string[] },
      AxiosResponse<Blob>
    >(
      '/contextCenter/drive/files/bulk/download',
      { ids },
      { responseType: 'blob' }
    );

    return response.data;
  } catch (error) {
    return normalizeBlobError(error);
  }
};

export const deleteAsset = async (
  id: string,
  hardDelete = false
): Promise<void> => {
  await APIClient.delete(`/attachments/${id}`, {
    params: { hardDelete },
  });
};

export const downloadAsset = async (id: string): Promise<Blob> => {
  const response = await APIClient.get<Blob>(`/attachments/${id}/download`, {
    params: { direct: false },
    responseType: 'blob',
  });

  return response.data;
};
