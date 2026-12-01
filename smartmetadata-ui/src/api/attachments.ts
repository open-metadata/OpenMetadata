/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { authorizationHeader, loadSession } from '@/auth/token';
import { apiBaseUrl, ApiError, readErrorMessage, refreshStoredSession } from './client';

/** Official generated/attachments/asset.ts AssetType.Inline. */
export const ASSET_TYPE_INLINE = 'Inline';

export interface UploadedAsset {
  url: string;
}

/**
 * Official rest/assetAPI.ts uploadAsset: POST /v1/attachments/upload
 * (existing official resource; no new backend). Multipart FormData with
 * file, entityLink, and assetType. apiRequest only carries JSON/text, so
 * this posts FormData directly (same pattern as uploadDriveFile) and
 * follows apiRequest's silent-refresh on 401.
 */
export async function uploadAsset(
  file: File,
  entityLink: string,
  assetType: string = ASSET_TYPE_INLINE,
  retried = false,
): Promise<UploadedAsset> {
  const formData = new FormData();
  formData.append('file', file);
  formData.append('entityLink', entityLink);
  formData.append('assetType', assetType);

  const headers: Record<string, string> = { Accept: 'application/json' };
  const session = loadSession(window.localStorage);
  if (session?.accessToken) {
    headers.Authorization = authorizationHeader(session.accessToken);
  }

  const response = await fetch(`${apiBaseUrl()}/v1/attachments/upload`, {
    method: 'POST',
    headers,
    body: formData,
  });
  const text = await response.text();
  if (!response.ok) {
    if (response.status === 401 && !retried && (await refreshStoredSession())) {
      return uploadAsset(file, entityLink, assetType, true);
    }
    throw new ApiError(response.status, text, readErrorMessage(text, response.status));
  }
  if (!text) {
    throw new ApiError(response.status, text, 'Failed to upload file');
  }
  const rec = JSON.parse(text) as { url?: unknown };
  if (typeof rec.url !== 'string' || rec.url.length === 0) {
    throw new ApiError(response.status, text, 'Failed to upload file');
  }
  return { url: rec.url };
}
