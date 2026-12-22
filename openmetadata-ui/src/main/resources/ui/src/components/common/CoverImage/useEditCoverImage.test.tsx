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
import { act, fireEvent, render, screen } from '@testing-library/react';
import { EntityType } from '../../../enums/entity.enum';
import {
  CoverImage,
  Domain,
  DomainType,
} from '../../../generated/entity/domains/domain';
import { useEditCoverImage } from './useEditCoverImage';

let mockSaveWith: CoverImage | undefined;

jest.mock('../../../utils/Domain/DomainClassBase', () => ({
  __esModule: true,
  default: { getCoverImageField: () => ({ name: 'coverImage' }) },
}));

jest.mock('./EditCoverImageModal', () => ({
  __esModule: true,
  default: ({ onSave }: { onSave: (c?: CoverImage) => Promise<void> }) => (
    <button data-testid="modal-save" onClick={() => onSave(mockSaveWith)} />
  ),
}));

const DOMAIN: Domain = {
  id: 'id-1',
  name: 'Engineering',
  fullyQualifiedName: 'Engineering',
  description: '',
  domainType: DomainType.Aggregate,
  style: {
    color: '#123456',
    iconURL: 'icon.svg',
    coverImage: { url: '/old.png' },
  },
};

const Harness = ({ onUpdate }: { onUpdate: (d: Domain) => Promise<void> }) => {
  const { coverAction, coverModal } = useEditCoverImage({
    entity: DOMAIN,
    entityType: EntityType.DOMAIN,
    canEdit: true,
    onUpdate,
  });

  return (
    <>
      {coverAction}
      {coverModal}
    </>
  );
};

const saveWith = async (coverImage?: CoverImage) => {
  mockSaveWith = coverImage;
  const onUpdate = jest.fn().mockResolvedValue(undefined);
  render(<Harness onUpdate={onUpdate} />);

  fireEvent.click(screen.getByTestId('edit-cover-button'));
  await act(async () => {
    fireEvent.click(screen.getByTestId('modal-save'));
  });

  return onUpdate;
};

describe('useEditCoverImage', () => {
  it('replaces the cover and keeps the color and icon', async () => {
    const onUpdate = await saveWith({ url: '/new.png', position: '-5%' });

    expect(onUpdate).toHaveBeenCalledWith({
      ...DOMAIN,
      style: {
        color: '#123456',
        iconURL: 'icon.svg',
        coverImage: { url: '/new.png', position: '-5%' },
      },
    });
    expect(screen.queryByTestId('modal-save')).not.toBeInTheDocument();
  });

  it('clears the cover on remove', async () => {
    const onUpdate = await saveWith(undefined);

    expect(onUpdate.mock.calls[0][0].style).toEqual({
      color: '#123456',
      iconURL: 'icon.svg',
      coverImage: undefined,
    });
  });
});
