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

import {
  act,
  fireEvent,
  render,
  screen,
  waitFor,
} from '@testing-library/react';
import {
  LineageLayer,
  PipelineViewMode,
} from '../../../../../../generated/configuration/lineageSettings';
import { SettingType } from '../../../../../../generated/settings/settings';
import {
  getSettingsByType,
  updateSettingsConfig,
} from '../../../../../../rest/settingConfigAPI';
import LineageSettings from './LineageSettings';
import LineageSettingsForm from './LineageSettingsForm';

jest.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}));

jest.mock('../../../../../../utils/DataQuality/FormFieldDocs', () => ({
  loadFormFieldDocs: jest.fn().mockResolvedValue({}),
}));

jest.mock('../../../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));

jest.mock('../../../../../../rest/settingConfigAPI', () => ({
  getSettingsByType: jest.fn(),
  updateSettingsConfig: jest.fn(),
}));

// The real tag picker searches tags over the API.
jest.mock('../../../../../common/TagSuggestion/TagSuggestion', () =>
  jest.fn(() => <div data-testid="tag-suggestion" />)
);

const mockSetAppPreferences = jest.fn();

jest.mock('../../../../../../hooks/useApplicationStore', () => ({
  useApplicationStore: (selector: (state: unknown) => unknown) =>
    selector({ setAppPreferences: mockSetAppPreferences }),
}));

const onNavigate = jest.fn();
const STORED = {
  upstreamDepth: 2,
  downstreamDepth: 3,
  lineageLayer: LineageLayer.ColumnLevelLineage,
  pipelineViewMode: PipelineViewMode.Node,
};

const inputOf = (testId: string) =>
  screen.getByTestId(testId).querySelector('input') as HTMLInputElement;

describe('LineageSettingsForm', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (getSettingsByType as jest.Mock).mockResolvedValue(STORED);
    (updateSettingsConfig as jest.Mock).mockImplementation((settings) =>
      Promise.resolve({ data: settings })
    );
  });

  it('saves depths and keeps the selected layer and view mode', async () => {
    render(<LineageSettingsForm showHint={false} onNavigate={onNavigate} />);
    await waitFor(() => expect(inputOf('field-upstream')).toHaveValue(2));

    fireEvent.change(inputOf('field-upstream'), { target: { value: '4' } });
    await act(async () => {
      fireEvent.click(screen.getByTestId('save-button'));
    });

    const expected = { ...STORED, upstreamDepth: 4 };

    expect(updateSettingsConfig).toHaveBeenCalledWith({
      config_type: SettingType.LineageSettings,
      config_value: expected,
    });
    // Lineage views read the depth from the store, so a save must refresh it.
    expect(mockSetAppPreferences).toHaveBeenCalledWith({
      lineageConfig: expected,
    });
    expect(onNavigate).toHaveBeenCalledWith({
      type: 'page',
      page: 'lineage',
      isEditing: false,
    });
  });

  it('keeps the settings the form does not edit', async () => {
    const stored = {
      ...STORED,
      graphPerformanceConfig: { enableCaching: false, cacheTTLSeconds: 300 },
    };
    (getSettingsByType as jest.Mock).mockResolvedValue(stored);

    render(<LineageSettingsForm showHint={false} onNavigate={onNavigate} />);
    await waitFor(() => expect(inputOf('field-upstream')).toHaveValue(2));

    fireEvent.change(inputOf('field-upstream'), { target: { value: '1' } });
    await act(async () => {
      fireEvent.click(screen.getByTestId('save-button'));
    });

    expect(updateSettingsConfig).toHaveBeenCalledWith({
      config_type: SettingType.LineageSettings,
      config_value: { ...stored, upstreamDepth: 1 },
    });
  });

  it('does not offer saving until the settings load', async () => {
    (getSettingsByType as jest.Mock)
      .mockRejectedValueOnce(new Error('unavailable'))
      .mockResolvedValueOnce(STORED);

    render(<LineageSettingsForm showHint={false} onNavigate={onNavigate} />);
    const reload = await screen.findByRole('button', { name: 'label.reload' });

    expect(screen.queryByTestId('save-button')).not.toBeInTheDocument();

    fireEvent.click(reload);

    await waitFor(() => expect(inputOf('field-upstream')).toHaveValue(2));

    expect(screen.getByTestId('save-button')).toBeInTheDocument();
  });

  it('requires both depths', async () => {
    render(<LineageSettingsForm showHint={false} onNavigate={onNavigate} />);
    await waitFor(() => expect(inputOf('field-downstream')).toHaveValue(3));

    fireEvent.change(inputOf('field-downstream'), { target: { value: '' } });
    await act(async () => {
      fireEvent.click(screen.getByTestId('save-button'));
    });

    expect(updateSettingsConfig).not.toHaveBeenCalled();
  });

  describe('architecture layers', () => {
    const LAYERS = [
      { name: 'bronze', fqnPatterns: ['*.*.bronze.*'] },
      { name: 'silver', tags: ['dbtTags.layer_silver'] },
    ];

    const lastSavedValue = () =>
      (updateSettingsConfig as jest.Mock).mock.calls[0][0].config_value;

    beforeEach(() => {
      (getSettingsByType as jest.Mock).mockResolvedValue({
        ...STORED,
        architectureLayers: LAYERS,
      });
    });

    it('saves edited layers in their new order', async () => {
      render(<LineageSettingsForm showHint={false} onNavigate={onNavigate} />);
      await screen.findByTestId('architecture-layer-1');

      fireEvent.change(screen.getByTestId('architecture-layer-0-name'), {
        target: { value: 'raw' },
      });
      fireEvent.click(screen.getByTestId('architecture-layer-1-move-up'));
      await act(async () => {
        fireEvent.click(screen.getByTestId('save-button'));
      });

      expect(lastSavedValue().architectureLayers).toEqual([
        LAYERS[1],
        { name: 'raw', fqnPatterns: ['*.*.bronze.*'] },
      ]);
    });

    it('drops the setting when every layer is removed', async () => {
      render(<LineageSettingsForm showHint={false} onNavigate={onNavigate} />);
      await screen.findByTestId('architecture-layer-1');

      fireEvent.click(screen.getByTestId('architecture-layer-1-remove'));
      fireEvent.click(screen.getByTestId('architecture-layer-0-remove'));
      await act(async () => {
        fireEvent.click(screen.getByTestId('save-button'));
      });

      expect(lastSavedValue().architectureLayers).toBeUndefined();
      expect(lastSavedValue().upstreamDepth).toBe(2);
    });

    it('does not save layers that share a name', async () => {
      render(<LineageSettingsForm showHint={false} onNavigate={onNavigate} />);
      await screen.findByTestId('architecture-layer-1');

      fireEvent.change(screen.getByTestId('architecture-layer-1-name'), {
        target: { value: 'Bronze' },
      });
      await act(async () => {
        fireEvent.click(screen.getByTestId('save-button'));
      });

      expect(updateSettingsConfig).not.toHaveBeenCalled();
      expect(screen.getByTestId('architecture-layers-error')).toHaveTextContent(
        'message.architecture-layers-invalid'
      );
      expect(screen.getAllByText('message.name-already-exists')).toHaveLength(
        2
      );
    });

    it('read-only view lists the layers in order', async () => {
      render(
        <LineageSettings
          onNavigate={onNavigate}
          onSetHeaderActions={jest.fn()}
        />
      );

      expect(
        await screen.findByTestId('architecture-layers-value')
      ).toHaveTextContent('bronze → silver');
    });
  });

  it('cancel returns to the read-only view', async () => {
    render(<LineageSettingsForm showHint={false} onNavigate={onNavigate} />);
    await screen.findByTestId('lineage-config-form');

    fireEvent.click(screen.getByTestId('cancel-button'));

    expect(onNavigate).toHaveBeenCalledWith({
      type: 'page',
      page: 'lineage',
      isEditing: false,
    });
  });

  it('read-only view shows the stored settings with readable labels', async () => {
    render(
      <LineageSettings onNavigate={onNavigate} onSetHeaderActions={jest.fn()} />
    );

    expect(await screen.findByTestId('upstream-depth-value')).toHaveTextContent(
      '2'
    );
    expect(screen.getByTestId('downstream-depth-value')).toHaveTextContent('3');
    expect(screen.getByTestId('lineage-layer-value')).toHaveTextContent(
      'label.column-level-lineage'
    );
    expect(screen.getByTestId('pipeline-view-mode-value')).toHaveTextContent(
      'label.node'
    );
  });
});
