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
import { EntityType } from '../../../../enums/entity.enum';
import { AssetType } from '../../../../generated/attachments/asset';
import { uploadAsset } from '../../../../rest/assetAPI';
import imageClassBase from './ImageClassBase';

jest.mock('../../../../rest/assetAPI', () => ({
  uploadAsset: jest.fn().mockResolvedValue({ url: '/api/v1/attachments/1' }),
}));

jest.mock('./EmbedLinkElement/EmbedLinkElement', () => jest.fn());
jest.mock('./UploadFile/UploadFileTab', () => jest.fn());

const file = new File(['img'], 'diagram.png', { type: 'image/png' });

describe('ImageClassBase.getBlockEditorAttachmentProps', () => {
  it.each([
    EntityType.GLOSSARY_TERM,
    EntityType.TABLE,
    EntityType.KNOWLEDGE_PAGE,
    undefined,
  ])('allows image upload for %s', (entityType) => {
    expect(
      imageClassBase.getBlockEditorAttachmentProps(entityType)?.allowImageUpload
    ).toBe(true);
  });

  it('uploads a description image against the description field link', async () => {
    const props = imageClassBase.getBlockEditorAttachmentProps(
      EntityType.GLOSSARY_TERM
    );

    const url = await props?.onImageUpload?.(
      file,
      EntityType.GLOSSARY_TERM,
      'glossary.term'
    );

    expect(url).toBe('/api/v1/attachments/1');
    expect(uploadAsset).toHaveBeenCalledWith(
      file,
      '<#E::glossaryTerm::glossary.term::description>',
      AssetType.Inline
    );
  });

  it('rejects an upload before the entity exists', async () => {
    const props = imageClassBase.getBlockEditorAttachmentProps();

    await expect(props?.onImageUpload?.(file)).rejects.toBe(
      'message.image-upload-after-asset-creation'
    );
  });
});
