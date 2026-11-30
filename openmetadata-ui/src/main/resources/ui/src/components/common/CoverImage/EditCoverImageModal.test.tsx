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
import { FieldProp, FieldTypes } from '@openmetadata/ui-core-components';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { EntityType } from '../../../enums/entity.enum';
import EditCoverImageModal, {
  EditCoverImageModalProps,
} from './EditCoverImageModal';

const mockOnImageUpload = jest.fn();

jest.mock('../../BlockEditor/Extensions/image/ImageClassBase', () => ({
  __esModule: true,
  default: {
    getAuthenticatedImageUrl: jest.fn(),
    getBlockEditorAttachmentProps: () => ({
      onImageUpload: (...args: unknown[]) => mockOnImageUpload(...args),
    }),
  },
}));

const FIELD: FieldProp = {
  id: 'root/coverImage',
  label: 'Cover',
  name: 'coverImage',
  required: false,
  type: FieldTypes.COVER_IMAGE_UPLOAD,
  props: { acceptedFileTypes: ['image/png'], maxSizeMB: 5 },
};

class LoadedImage {
  naturalWidth = 800;
  naturalHeight = 400;
  onload?: () => void;

  set src(_value: string) {
    setTimeout(() => this.onload?.());
  }
}

const renderModal = (props: Partial<EditCoverImageModalProps> = {}) => {
  const onSave = jest.fn().mockResolvedValue(undefined);
  render(
    <EditCoverImageModal
      entityFqn="Engineering"
      entityName="Engineering"
      entityType={EntityType.DOMAIN}
      field={FIELD}
      onCancel={jest.fn()}
      onSave={onSave}
      {...props}
    />
  );

  return { onSave };
};

describe('EditCoverImageModal', () => {
  beforeAll(() => {
    global.Image = LoadedImage as unknown as typeof Image;
    URL.createObjectURL = jest.fn(() => 'blob:cover');
    URL.revokeObjectURL = jest.fn();
  });

  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('shows the default gradient and keeps Save disabled until something changes', () => {
    renderModal();

    expect(screen.getByText('label.current-cover')).toBeInTheDocument();
    expect(screen.getByText('label.default-gradient')).toBeInTheDocument();
    expect(
      screen.getByTestId('cover-image-upload-empty-zone')
    ).toBeInTheDocument();
    expect(screen.getByTestId('edit-cover-save')).toBeDisabled();
  });

  it('uploads a new image and saves its url', async () => {
    mockOnImageUpload.mockResolvedValue('/api/v1/attachments/1');
    const { onSave } = renderModal();
    const file = new File(['img'], 'engineering-cover.png', {
      type: 'image/png',
    });

    const input = screen
      .getByTestId('cover-image-upload-empty-zone')
      .querySelector('input[type="file"]') as HTMLInputElement;
    fireEvent.change(input, { target: { files: [file] } });

    expect(
      await screen.findByText('engineering-cover.png')
    ).toBeInTheDocument();
    expect(screen.getByText('label.new')).toBeInTheDocument();

    fireEvent.click(screen.getByTestId('edit-cover-save'));

    await waitFor(() =>
      expect(onSave).toHaveBeenCalledWith({
        url: '/api/v1/attachments/1',
        position: undefined,
      })
    );

    expect(mockOnImageUpload).toHaveBeenCalledWith(
      file,
      EntityType.DOMAIN,
      'Engineering'
    );
  });

  it('removes an existing cover and saves without one', async () => {
    const { onSave } = renderModal({
      coverImage: { url: 'https://example.com/cover.png', position: '-10%' },
    });

    expect(screen.getByText('label.current-cover')).toBeInTheDocument();
    expect(screen.getByTestId('edit-cover-save')).toBeDisabled();

    fireEvent.click(screen.getByTestId('edit-cover-remove'));

    expect(screen.getByText('label.default-gradient')).toBeInTheDocument();

    fireEvent.click(screen.getByTestId('edit-cover-save'));

    await waitFor(() => expect(onSave).toHaveBeenCalledWith(undefined));

    expect(mockOnImageUpload).not.toHaveBeenCalled();
  });
});
