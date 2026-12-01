/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { uploadAsset } from '@/api/attachments';

const ENTITY_LINK_SEPARATOR = '::';

/** Official EntityLink.getEntityLink (utils/EntityLink.ts). */
export function getEntityLink(entityType: string, entityFqn: string, field?: string): string {
  if (field) {
    return `<#E${ENTITY_LINK_SEPARATOR}${entityType}${ENTITY_LINK_SEPARATOR}${entityFqn}${ENTITY_LINK_SEPARATOR}${field}>`;
  }
  return `<#E${ENTITY_LINK_SEPARATOR}${entityType}${ENTITY_LINK_SEPARATOR}${entityFqn}>`;
}

/** Official CoverImageUploadUtils CoverImageFileValue. */
export interface CoverImageFileValue {
  file: File;
  position?: { y?: string };
}

/**
 * Official ImageClassBase.getBlockEditorAttachmentProps onImageUpload:
 * uploadAsset(file, EntityLink(entityType, fqn, field), AssetType.Inline).
 * For non-knowledge-page entities the official field is `description`.
 */
export async function onImageUpload(file: File, entityType: string, entityFqn: string): Promise<string> {
  if (!entityType || !entityFqn) {
    throw new Error('image-upload-after-asset-creation');
  }
  const field = entityType === 'knowledgePage' ? undefined : 'description';
  const response = await uploadAsset(file, getEntityLink(entityType, entityFqn, field));
  if (!response.url) {
    throw new Error('failed-to-upload-file');
  }
  return response.url;
}

export interface HandleCoverImageUploadOptions<T> {
  coverImageData?: CoverImageFileValue;
  createdEntity: T;
  entityType: string;
  onUpdate: (entity: T, coverImageUrl: string, position?: string) => Promise<T>;
}

/** Official CoverImageUploadUtils.handleCoverImageUpload. */
export async function handleCoverImageUpload<T extends { fullyQualifiedName?: string }>(
  options: HandleCoverImageUploadOptions<T>,
): Promise<{ entity: T; uploadFailed: boolean }> {
  const { coverImageData, createdEntity, entityType, onUpdate } = options;
  if (!coverImageData?.file) {
    return { entity: createdEntity, uploadFailed: false };
  }
  try {
    const uploadedUrl = await onImageUpload(
      coverImageData.file,
      entityType,
      createdEntity.fullyQualifiedName ?? '',
    );
    const updatedEntity = await onUpdate(createdEntity, uploadedUrl, coverImageData.position?.y);
    return { entity: updatedEntity, uploadFailed: false };
  } catch {
    return { entity: createdEntity, uploadFailed: true };
  }
}

export interface CoverImageStylePatch {
  url: string;
  position?: string;
}

/** Official createEntityWithCoverImage patch payload for style.coverImage. */
export function coverImageStyleValue(url: string, position?: string): CoverImageStylePatch {
  return position !== undefined ? { url, position } : { url };
}

export function coverImageJsonPatch(
  existingStyle: Record<string, unknown> | undefined,
  url: string,
  position?: string,
): unknown[] {
  const coverImage = coverImageStyleValue(url, position);
  if (!existingStyle) {
    return [{ op: 'add', path: '/style', value: { coverImage } }];
  }
  if (existingStyle.coverImage === undefined) {
    return [{ op: 'add', path: '/style/coverImage', value: coverImage }];
  }
  return [{ op: 'replace', path: '/style/coverImage', value: coverImage }];
}

export interface CreateEntityWithCoverImageOptions<TForm, TEntity extends { id: string; fullyQualifiedName?: string }> {
  formData: TForm & { coverImage?: CoverImageFileValue };
  entityType: string;
  createEntity: (cleanFormData: TForm) => Promise<TEntity>;
  patchEntity: (entityId: string, patch: unknown[]) => Promise<TEntity>;
}

/**
 * Official CoverImageUploadUtils.createEntityWithCoverImage (create,
 * then upload with the real FQN, then patch style.coverImage). Caller
 * shows success / upload-failed toasts.
 */
export async function createEntityWithCoverImage<
  TForm,
  TEntity extends { id: string; fullyQualifiedName?: string; style?: Record<string, unknown> },
>(
  options: CreateEntityWithCoverImageOptions<TForm, TEntity>,
): Promise<{ entity: TEntity; uploadFailed: boolean }> {
  const { formData, entityType, createEntity, patchEntity } = options;
  const coverImageData = formData.coverImage;
  const { coverImage: _omit, ...rest } = formData as TForm & { coverImage?: CoverImageFileValue };
  const createdEntity = await createEntity(rest as TForm);
  if (!coverImageData?.file) {
    return { entity: createdEntity, uploadFailed: false };
  }
  return handleCoverImageUpload({
    coverImageData,
    createdEntity,
    entityType,
    onUpdate: async (entity, coverImageUrl, position) => {
      const patch = coverImageJsonPatch(
        entity.style as Record<string, unknown> | undefined,
        coverImageUrl,
        position,
      );
      return patchEntity(entity.id, patch);
    },
  });
}
