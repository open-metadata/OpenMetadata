/*
 *  Copyright 2024 Collate.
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
import { RightOutlined } from '@ant-design/icons';
import { Select, Space, Typography } from 'antd';
import { DefaultOptionType } from 'antd/lib/select';
import { debounce } from 'lodash';
import React, {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { Node } from 'reactflow';
import {
  DEBOUNCE_TIMEOUT,
  INITIAL_NODE_ITEMS_LENGTH,
  NODE_ITEMS_PAGE_SIZE,
  ZOOM_TRANSITION_DURATION,
} from '../../../../constants/Lineage.constants';
import { useLineageProvider } from '../../../../context/LineageProvider/LineageProvider';
import { LineagePlatformView } from '../../../../context/LineageProvider/LineageProvider.interface';
import { EntityLineageNodeType } from '../../../../enums/entity.enum';
import { Column } from '../../../../generated/entity/data/table';
import { useLineageStore } from '../../../../hooks/useLineageStore';
import { searchLineageNodes } from '../../../../rest/lineageAPI';
import { EntityIconSize } from '../../../../utils/EntityIconUtils';
import { getEntityChildrenAndLabel } from '../../../../utils/EntityLineageNodeUtils';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { LINEAGE_SEARCH_MIN_LENGTH } from '../../../../utils/Lineage/LineageQuery.utils';
import searchClassBase from '../../../../utils/SearchClassBase';
import serviceUtilClassBase from '../../../../utils/ServiceUtilClassBase';
import Loader from '../../../common/Loader/Loader';
import { LineageSearchMatch } from '../../../Lineage/Lineage.interface';
import { getNodeOptionSubtitle } from './LineageSearchSelect.utils';

/** A server match not drawn yet: shown whatever the typed text. */
type LineageSearchOption = DefaultOptionType & { remote?: boolean };

/**
 * The path under an option's name, so assets that share a display name (Looker
 * views across models, tables across schemas) can be told apart. Built when
 * the option renders, not for every node each time the options are rebuilt.
 */
const NodeOptionLabel = ({ match }: { match: LineageSearchMatch }) => {
  const subtitle = getNodeOptionSubtitle(match);

  return (
    <Space
      align="start"
      data-testid={`option-${match.fullyQualifiedName}`}
      size={0}>
      <img
        alt={match.serviceType}
        className="m-r-xss"
        height="16px"
        src={serviceUtilClassBase.getServiceTypeLogo(match)}
        width="16px"
      />
      <div className="d-flex flex-col">
        <Typography.Text>{getEntityName(match)}</Typography.Text>
        {subtitle && (
          <Typography.Text
            className="text-grey-muted text-xs"
            data-testid={`option-subtitle-${match.fullyQualifiedName}`}>
            {subtitle}
          </Typography.Text>
        )}
      </div>
    </Space>
  );
};

/**
 * The option for a node: one drawn on the graph, or a server match not drawn
 * yet, so the two always render alike.
 */
const getNodeOption = (match: LineageSearchMatch): LineageSearchOption => ({
  label: <NodeOptionLabel match={match} />,
  value: match.fullyQualifiedName,
  dataLabel: getEntityName(match),
});

const LineageSearchSelect = () => {
  const { t } = useTranslation();
  const {
    nodes,
    reactFlowInstance,
    onNodeClick,
    entityFqn,
    entityType,
    queryFilter,
    timeFilter,
    revealNode,
  } = useLineageProvider();
  const {
    zoomValue,
    isPlatformLineage,
    platformView,
    setSelectedColumn,
    lineageConfig,
    isColumnLevelLineage,
  } = useLineageStore();
  // Nodes of the whole lineage that match the typed text, found on the server.
  // Those not drawn yet are offered below the drawn matches.
  const [remoteOptions, setRemoteOptions] = useState<LineageSearchOption[]>([]);
  const remoteRequestRef = useRef(0);
  const remoteAbortRef = useRef<AbortController>();
  // True from the keystroke until the server answers, so "No data" never
  // shows while the whole-lineage search is still running.
  const [isSearching, setIsSearching] = useState(false);
  const pendingRevealRef = useRef<string>();
  const [isDropdownOpen, setIsDropdownOpen] = useState(false);
  const [allOptions, setAllOptions] = useState<DefaultOptionType[]>([]);
  const [renderedOptions, setRenderedOptions] = useState<DefaultOptionType[]>(
    []
  );
  const [searchValue, setSearchValue] = useState<string>('');
  const [isLoading, setIsLoading] = useState(false);

  const generateNodeOptions = useCallback(() => {
    const optionsMap: Map<string, DefaultOptionType> = new Map();

    nodes.forEach((nodeObj) => {
      if (nodeObj.type === EntityLineageNodeType.LOAD_MORE) {
        return;
      }
      const { node } = nodeObj.data;
      if (!node?.fullyQualifiedName) {
        return;
      }

      const nodeOption = getNodeOption(node);
      optionsMap.set(node.fullyQualifiedName, nodeOption);

      // Columns are offered only in column-level lineage, where they are drawn.
      if (!isColumnLevelLineage) {
        return;
      }

      const { children: childrenFlatten } = getEntityChildrenAndLabel(node);

      childrenFlatten.forEach((column: Column) => {
        const columnOption = {
          label: (
            <div
              className="d-flex items-center gap-1"
              data-testid={`option-${column.fullyQualifiedName}`}>
              <div className="d-flex items-center gap-1">
                <img
                  alt={node.serviceType}
                  height="16px"
                  src={serviceUtilClassBase.getServiceTypeLogo(node)}
                  width="16px"
                />
                <Typography.Text className="text-grey-muted text-xs">
                  {getEntityName(node)}
                </Typography.Text>
                <RightOutlined className="text-grey-muted text-xss" />
              </div>
              <div className="d-flex items-center gap-1 ">
                {searchClassBase.getEntityIconWithBg(
                  node.entityType ?? '',
                  EntityIconSize.Size14
                )}
                <Typography.Text>{getEntityName(column)}</Typography.Text>
              </div>
            </div>
          ),
          value: column.fullyQualifiedName,
          dataLabel: getEntityName(column),
        };
        optionsMap.set(columnOption.value, columnOption);
      });
    });

    return Array.from(optionsMap.values());
  }, [nodes, isColumnLevelLineage]);

  useEffect(() => {
    if (isDropdownOpen && allOptions.length === 0) {
      setIsLoading(true);
      const options = generateNodeOptions();
      setAllOptions(options);
      setRenderedOptions(options.slice(0, INITIAL_NODE_ITEMS_LENGTH));
      setIsLoading(false);
    }
  }, [isDropdownOpen, allOptions.length, generateNodeOptions]);

  useEffect(() => {
    setAllOptions([]);
    setRenderedOptions([]);
    setSearchValue('');
  }, [nodes, isColumnLevelLineage]);

  const filterOptions = useCallback(
    (value: string) => {
      if (value) {
        const filteredOptions = allOptions.filter((option) =>
          option.dataLabel
            ?.toString()
            .toLowerCase()
            .includes(value.toLowerCase())
        );
        setRenderedOptions(filteredOptions);
      } else {
        setRenderedOptions(allOptions.slice(0, INITIAL_NODE_ITEMS_LENGTH));
      }
    },
    [allOptions]
  );

  // Create a debounced version of the filter function
  const debouncedFilterOptions = useMemo(
    () => debounce(filterOptions, DEBOUNCE_TIMEOUT),
    [filterOptions]
  );

  // Cleanup debounce on unmount
  useEffect(() => {
    return () => {
      debouncedFilterOptions.cancel();
    };
  }, [debouncedFilterOptions]);

  const searchRemoteOptions = useCallback(
    async (value: string) => {
      const requestId = ++remoteRequestRef.current;
      remoteAbortRef.current?.abort();
      if (value.trim().length < LINEAGE_SEARCH_MIN_LENGTH || !entityFqn) {
        setRemoteOptions([]);
        setIsSearching(false);

        return;
      }
      const controller = new AbortController();
      remoteAbortRef.current = controller;
      try {
        const matches = await searchLineageNodes(
          {
            fqn: entityFqn,
            type: entityType,
            upstreamDepth: lineageConfig.upstreamDepth,
            downstreamDepth: lineageConfig.downstreamDepth,
            startTime: timeFilter?.startTime,
            endTime: timeFilter?.endTime,
          },
          value,
          queryFilter || undefined,
          controller.signal
        );
        if (requestId === remoteRequestRef.current) {
          setRemoteOptions(
            matches.map((match) => ({ ...getNodeOption(match), remote: true }))
          );
        }
      } catch {
        // The drawn matches still show; a failed server search adds none.
        if (requestId === remoteRequestRef.current) {
          setRemoteOptions([]);
        }
      } finally {
        if (requestId === remoteRequestRef.current) {
          setIsSearching(false);
        }
      }
    },
    [
      entityFqn,
      entityType,
      lineageConfig.upstreamDepth,
      lineageConfig.downstreamDepth,
      timeFilter?.startTime,
      timeFilter?.endTime,
      queryFilter,
    ]
  );

  const debouncedSearchRemoteOptions = useMemo(
    () => debounce(searchRemoteOptions, DEBOUNCE_TIMEOUT),
    [searchRemoteOptions]
  );

  useEffect(() => {
    return () => {
      debouncedSearchRemoteOptions.cancel();
      remoteAbortRef.current?.abort();
      setIsSearching(false);
    };
  }, [debouncedSearchRemoteOptions]);

  // Drawn matches first, then the server's matches that are not drawn.
  const displayedOptions = useMemo(() => {
    if (!searchValue) {
      return renderedOptions;
    }
    const drawn = new Set(allOptions.map((option) => option.value));

    return [
      ...renderedOptions,
      ...remoteOptions.filter((option) => !drawn.has(option.value)),
    ];
  }, [allOptions, remoteOptions, renderedOptions, searchValue]);

  const handleSearch = (value: string) => {
    setSearchValue(value);
    setIsSearching(
      Boolean(entityFqn) && value.trim().length >= LINEAGE_SEARCH_MIN_LENGTH
    );
    debouncedFilterOptions(value);
    debouncedSearchRemoteOptions(value);
    // A pick clears the search text too; only new text cancels a reveal.
    if (value) {
      pendingRevealRef.current = undefined;
    }
  };

  const loadMoreData = () => {
    if (searchValue) {
      // If searching, just use the filtered options from allOptions
      filterOptions(searchValue);
    } else {
      const nextLength = Math.min(
        renderedOptions.length + NODE_ITEMS_PAGE_SIZE,
        allOptions.length
      );
      setRenderedOptions(allOptions.slice(0, nextLength));
    }
  };

  const handleDropdownVisibleChange = useCallback(
    (open: boolean) => {
      setIsDropdownOpen(open);
      if (!open) {
        setSearchValue('');
        setRenderedOptions(allOptions.slice(0, INITIAL_NODE_ITEMS_LENGTH));
        debouncedFilterOptions.cancel();
        debouncedSearchRemoteOptions.cancel();
        remoteAbortRef.current?.abort();
        setIsSearching(false);
      }
    },
    [allOptions, debouncedFilterOptions, debouncedSearchRemoteOptions]
  );

  const handlePopupScroll = (e: React.UIEvent<HTMLElement, UIEvent>) => {
    const { scrollTop, scrollHeight, clientHeight } = e.currentTarget;
    if (scrollTop + clientHeight >= scrollHeight - 10) {
      loadMoreData();
    }
  };

  const onOptionSelect = useCallback(
    (value?: string) => {
      // Clearing passes no value; a dropped node has no FQN either, so only
      // look for a node when there is a value to match.
      const selectedNode = value
        ? nodes.find(
            (node: Node) => node.data?.node?.fullyQualifiedName === value
          )
        : undefined;
      if (selectedNode) {
        const { position } = selectedNode;
        onNodeClick(selectedNode);
        reactFlowInstance?.setCenter(position.x, position.y, {
          duration: ZOOM_TRANSITION_DURATION,
          zoom: zoomValue,
        });
      } else if (remoteOptions.some((option) => option.value === value)) {
        // Not drawn yet: draw it with its path; the effect below selects it
        // once it is drawn. If it is not drawn, nothing is pending, so a later
        // Load more that draws it does not open it unasked.
        pendingRevealRef.current = value;
        revealNode(value ?? '').then((drawn) => {
          if (!drawn && pendingRevealRef.current === value) {
            pendingRevealRef.current = undefined;
          }
        });
      } else {
        setSelectedColumn(value ?? '');
      }
    },
    [
      onNodeClick,
      reactFlowInstance,
      remoteOptions,
      revealNode,
      setSelectedColumn,
      nodes,
      zoomValue,
    ]
  );

  useEffect(() => {
    const pending = pendingRevealRef.current;
    const isDrawn = nodes.some(
      (node: Node) => node.data?.node?.fullyQualifiedName === pending
    );
    if (pending && isDrawn) {
      pendingRevealRef.current = undefined;
      onOptionSelect(pending);
    }
  }, [nodes, onOptionSelect]);

  if (isPlatformLineage || platformView !== LineagePlatformView.None) {
    return null;
  }

  const searchingIndicator = (
    <div className="flex-center p-y-xs" data-testid="lineage-search-loading">
      <Loader size="x-small" />
    </div>
  );

  const noResultsState = isColumnLevelLineage ? (
    t('label.no-data-found')
  ) : (
    <div
      className="d-flex flex-col items-center"
      data-testid="lineage-search-no-results">
      <Typography.Text type="secondary">
        {t('label.no-data-found')}
      </Typography.Text>
      <Typography.Text className="text-xs" type="secondary">
        {t('message.lineage-search-enable-column-lineage')}
      </Typography.Text>
    </div>
  );

  return (
    <Select
      allowClear
      showSearch
      className="custom-control-search-box"
      data-testid="lineage-search"
      dropdownMatchSelectWidth={false}
      dropdownRender={(menu) => (
        <>
          {menu}
          {isSearching && displayedOptions.length > 0 && searchingIndicator}
        </>
      )}
      // Grow to fit long asset paths, up to half the screen.
      dropdownStyle={{ maxWidth: '50vw' }}
      filterOption={(input, option) =>
        Boolean((option as LineageSearchOption | undefined)?.remote) ||
        String(option?.dataLabel ?? '')
          .toLowerCase()
          .includes(input.toLowerCase())
      }
      listHeight={300}
      loading={isLoading}
      notFoundContent={isSearching ? searchingIndicator : noResultsState}
      optionLabelProp="dataLabel"
      options={displayedOptions}
      placeholder={t('label.search-entity', {
        entity: isColumnLevelLineage
          ? t('label.assets-and-columns')
          : t('label.asset-plural'),
      })}
      popupClassName="lineage-search-options-list"
      searchValue={searchValue}
      onChange={onOptionSelect}
      onDropdownVisibleChange={handleDropdownVisibleChange}
      onPopupScroll={handlePopupScroll}
      onSearch={handleSearch}
    />
  );
};

export default React.memo(LineageSearchSelect);
