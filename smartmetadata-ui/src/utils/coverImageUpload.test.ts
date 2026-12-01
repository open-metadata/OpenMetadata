/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { describe, expect, it, vi } from 'vitest';
import {
  coverImageJsonPatch,
  createEntityWithCoverImage,
  getEntityLink,
  handleCoverImageUpload,
} from './coverImageUpload';

vi.mock('@/api/attachments', () => ({
  uploadAsset: vi.fn(async () => ({ url: '/api/v1/attachments/abc/download' })),
}));

describe('coverImageUpload (official CoverImageUploadUtils + EntityLink)', () => {
  it('builds official entity links, including the description field for domains', () => {
    expect(getEntityLink('domain', 'Marketing', 'description')).toBe(
      '<#E::domain::Marketing::description>',
    );
    expect(getEntityLink('dataProduct', 'Sales.Orders')).toBe('<#E::dataProduct::Sales.Orders>');
  });

  it('patches style.coverImage as the official {url, position} object', () => {
    expect(coverImageJsonPatch(undefined, '/api/v1/attachments/a/download', '-16%')).toEqual([
      { op: 'add', path: '/style', value: { coverImage: { url: '/api/v1/attachments/a/download', position: '-16%' } } },
    ]);
    expect(coverImageJsonPatch({ color: '#005587' }, '/api/v1/attachments/a/download')).toEqual([
      { op: 'add', path: '/style/coverImage', value: { url: '/api/v1/attachments/a/download' } },
    ]);
  });

  it('creates first, then uploads with the real FQN, then patches; create is kept if upload fails', async () => {
    const created = { id: 'd1', fullyQualifiedName: 'Marketing', style: { color: '#111' } };
    const patched = { ...created, style: { color: '#111', coverImage: { url: '/api/v1/attachments/abc/download' } } };
    const createEntity = vi.fn(async () => created);
    const patchEntity = vi.fn(async () => patched);
    const file = new File(['img'], 'cover.png', { type: 'image/png' });
    const result = await createEntityWithCoverImage({
      formData: { name: 'Marketing', coverImage: { file } },
      entityType: 'domain',
      createEntity,
      patchEntity,
    });
    expect(createEntity).toHaveBeenCalledWith({ name: 'Marketing' });
    expect(patchEntity).toHaveBeenCalledWith('d1', [
      { op: 'add', path: '/style/coverImage', value: { url: '/api/v1/attachments/abc/download' } },
    ]);
    expect(result).toEqual({ entity: patched, uploadFailed: false });

    const { uploadAsset } = await import('@/api/attachments');
    vi.mocked(uploadAsset).mockRejectedValueOnce(new Error('fail'));
    const failed = await handleCoverImageUpload({
      coverImageData: { file },
      createdEntity: created,
      entityType: 'domain',
      onUpdate: async () => patched,
    });
    expect(failed).toEqual({ entity: created, uploadFailed: true });
  });
});
