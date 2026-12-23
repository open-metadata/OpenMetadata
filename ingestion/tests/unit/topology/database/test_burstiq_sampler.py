#  Copyright 2025 Collate
#  Licensed under the Collate Community License, Version 1.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  https://github.com/open-metadata/OpenMetadata/blob/main/ingestion/LICENSE
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.
"""
Unit tests for BurstIQSampler.

Covers: get_client, raw_dataset pagination/sampling, fetch_sample_data,
_cast_dataframe type coercion, and fallback methods.
"""

import math
from unittest.mock import Mock, PropertyMock, patch
from uuid import uuid4

import pandas as pd
import pytest

from metadata.generated.schema.entity.data.table import Column as EntityColumn
from metadata.generated.schema.entity.data.table import (
    ColumnName,
    DataType,
    PartitionIntervalTypes,
    PartitionProfilerConfig,
    Table,
    TableData,
)
from metadata.generated.schema.entity.services.connections.database.burstIQConnection import (
    BurstIQConnection,
)
from metadata.generated.schema.type.basic import ProfileSampleType
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.generated.schema.type.samplingConfig import ProfileSampleConfig, SampleConfigType
from metadata.generated.schema.type.staticSamplingConfig import StaticSamplingConfig
from metadata.sampler.models import SampleConfig
from metadata.sampler.pandas.burstiq.sampler import (
    _MAX_PROFILE_ROWS,
    _PAGE_SIZE,
    BurstIQSampler,
)
from metadata.utils.constants import SAMPLE_DATA_MAX_CELL_LENGTH
from metadata.utils.sqa_like_column import SQALikeColumn


class _ConcreteBurstIQSampler(BurstIQSampler):
    """Concrete subclass used in tests — provides get_columns() which BurstIQSampler
    leaves abstract (it is normally supplied by the profiler interface layer)."""

    def get_columns(self):
        return [SQALikeColumn(name=col.name.root, type=col.dataType) for col in (self.entity.columns or [])]


BURSTIQ_CONNECTION = BurstIQConnection(
    username="u",
    password="p",
    realmName="realm",
    biqSdzName="sdz",
    biqCustomerName="cust",
)

TABLE_ENTITY = Table(
    id=uuid4(),
    name="TestChain",
    databaseSchema=EntityReference(id=uuid4(), type="databaseSchema", name="schema"),
    columns=[
        EntityColumn(name=ColumnName("score"), dataType=DataType.DOUBLE),
        EntityColumn(name=ColumnName("age"), dataType=DataType.INT),
        EntityColumn(name=ColumnName("created_at"), dataType=DataType.DATETIME),
    ],
)


@pytest.fixture
def mock_client():
    return Mock()


@pytest.fixture
def sampler(mock_client):
    with patch(
        "metadata.sampler.pandas.sampler.get_ssl_connection",
        return_value=mock_client,
    ):
        s = _ConcreteBurstIQSampler(
            service_connection_config=BURSTIQ_CONNECTION,
            ometa_client=None,
            entity=TABLE_ENTITY,
        )
    return s  # noqa: RET504


@pytest.fixture
def partitioned_sampler(sampler, mock_client, monkeypatch):
    monkeypatch.setattr("metadata.sampler.pandas.burstiq.sampler._PAGE_SIZE", 50)
    sampler.sample_config = SampleConfig(
        profileSampleConfig=ProfileSampleConfig(config=StaticSamplingConfig(profileSample=50))
    )
    sampler.partition_details = PartitionProfilerConfig(
        enablePartitioning=True,
        partitionColumnName="score",
        partitionIntervalType=PartitionIntervalTypes.INTEGER_RANGE,
        partitionIntegerRangeStart=50,
        partitionIntegerRangeEnd=99,
    )
    mock_client.get_chain_metrics.return_value = {"TestChain": 100}
    mock_client.get_records_by_tql.side_effect = lambda chain, limit, skip: [
        {"score": i} for i in range(skip, min(skip + limit, 100))
    ]
    return sampler


class TestBurstIQSamplerGetClient:
    def test_get_client_returns_connection(self, sampler):
        assert sampler.client is sampler.connection


class TestBurstIQSamplerRawDataset:
    def test_rows_sample_type_limits_to_exact_count(self, sampler, mock_client):
        sampler.sample_config = SampleConfig(
            profileSampleConfig=ProfileSampleConfig(
                config=StaticSamplingConfig(
                    profileSample=3,
                    profileSampleType=ProfileSampleType.ROWS,
                )
            )
        )
        mock_client.get_records_by_tql.return_value = [{"score": 1.0, "age": i} for i in range(3)]

        dfs = list(sampler.raw_dataset())

        mock_client.get_records_by_tql.assert_called_once_with("TestChain", limit=3, skip=0)
        assert len(dfs) == 1
        assert len(dfs[0]) == 3

    def test_percentage_sample_type_queries_chain_metrics(self, sampler, mock_client):
        sampler.sample_config = SampleConfig(
            profileSampleConfig=ProfileSampleConfig(
                config=StaticSamplingConfig(
                    profileSample=50,
                    profileSampleType=ProfileSampleType.PERCENTAGE,
                )
            )
        )
        mock_client.get_chain_metrics.return_value = {"TestChain": 100}
        mock_client.get_records_by_tql.return_value = [{"score": float(i)} for i in range(50)]

        dfs = list(sampler.raw_dataset())

        mock_client.get_chain_metrics.assert_called_once()
        mock_client.get_records_by_tql.assert_called_once_with("TestChain", limit=50, skip=0)
        assert sum(len(df) for df in dfs) == 50

    @pytest.mark.parametrize(
        "profile_sample,profile_sample_type,chain_size,expected_rows",
        [
            (1, ProfileSampleType.PERCENTAGE, 100, 1),
            (10, ProfileSampleType.PERCENTAGE, 100, 10),
            (50, ProfileSampleType.PERCENTAGE, 100, 50),
            (50, ProfileSampleType.PERCENTAGE, 2 * (_PAGE_SIZE + 1), _PAGE_SIZE + 1),
            (50, ProfileSampleType.ROWS, 100, 50),
        ],
    )
    def test_static_sample_limits_profile_dataset_once(
        self, sampler, mock_client, profile_sample, profile_sample_type, chain_size, expected_rows
    ):
        sampler.sample_config = SampleConfig(
            profileSampleConfig=ProfileSampleConfig(
                config=StaticSamplingConfig(
                    profileSample=profile_sample,
                    profileSampleType=profile_sample_type,
                )
            )
        )
        mock_client.get_chain_metrics.return_value = {"TestChain": chain_size}
        mock_client.get_records_by_tql.side_effect = lambda chain, limit, skip: [
            {"score": i} for i in range(skip, min(skip + limit, chain_size))
        ]

        assert sum(len(frame) for frame in sampler.get_dataset()()) == expected_rows
        assert sum(len(frame) for frame in sampler.raw_dataset()) == expected_rows

    def test_dynamic_percentage_samples_the_fetched_dataset(self, sampler, mock_client):
        sampler.sample_config = SampleConfig(
            profileSampleConfig=ProfileSampleConfig.model_validate(
                {
                    "sampleConfigType": SampleConfigType.DYNAMIC,
                    "config": {
                        "smartSampling": False,
                        "thresholds": [
                            {
                                "rowCountThreshold": 100,
                                "profileSample": 50,
                                "profileSampleType": ProfileSampleType.PERCENTAGE,
                            }
                        ],
                    },
                }
            )
        )
        mock_client.get_records_by_tql.return_value = [{"score": i} for i in range(100)]

        assert sum(len(frame) for frame in sampler.get_dataset()()) == 50
        assert sum(len(frame) for frame in sampler.raw_dataset()) == 100

    @pytest.mark.parametrize("profile_sample, expected_rows", [(50, 25), (100, 50)])
    def test_partition_is_filtered_before_sampling(
        self, partitioned_sampler, mock_client, profile_sample, expected_rows
    ):
        partitioned_sampler.sample_config = SampleConfig(
            profileSampleConfig=ProfileSampleConfig(config=StaticSamplingConfig(profileSample=profile_sample))
        )
        mock_client.get_chain_metrics.return_value = {"TestChain": 50}

        scores = [score for frame in partitioned_sampler.get_dataset()() for score in frame["score"]]

        assert len(scores) == expected_rows
        assert all(50 <= score <= 99 for score in scores)

    @pytest.mark.parametrize("scan_limit", [99, 100])
    def test_partition_scan_reports_incomplete_results(self, partitioned_sampler, monkeypatch, scan_limit):
        monkeypatch.setattr("metadata.sampler.pandas.burstiq.sampler._MAX_PROFILE_ROWS", scan_limit)

        if scan_limit == 99:
            with pytest.raises(RuntimeError, match="partition scan exceeds the 99-row limit"):
                partitioned_sampler.get_dataset()
        else:
            assert sum(len(frame) for frame in partitioned_sampler.get_dataset()()) == 25

    def test_sample_query_takes_precedence_over_partition(self, partitioned_sampler, monkeypatch):
        monkeypatch.setattr("metadata.sampler.pandas.burstiq.sampler._MAX_PROFILE_ROWS", 49)
        partitioned_sampler.sample_query = "score < 50"

        scores = [score for frame in partitioned_sampler.get_dataset()() for score in frame["score"]]

        assert scores == list(range(50))

    def test_no_sample_fetches_all_via_pagination(self, sampler, mock_client):
        sampler.sample_config = SampleConfig()
        mock_client.get_records_by_tql.return_value = [{"score": float(i)} for i in range(10)]

        dfs = list(sampler.raw_dataset())

        mock_client.get_chain_metrics.assert_not_called()
        assert sum(len(df) for df in dfs) == 10

    def test_no_sample_caps_at_max_profile_rows(self, sampler):
        sampler.sample_config = SampleConfig()

        assert sampler._compute_total_limit("TestChain") == _MAX_PROFILE_ROWS

    def test_empty_chain_yields_single_empty_dataframe(self, sampler, mock_client):
        sampler.sample_config = SampleConfig()
        mock_client.get_records_by_tql.return_value = []

        dfs = list(sampler.raw_dataset())

        mock_client.get_chain_metrics.assert_not_called()
        assert len(dfs) == 1
        assert dfs[0].empty

    def test_pagination_splits_into_multiple_pages(self, sampler, mock_client):
        sampler.sample_config = SampleConfig()
        page1 = [{"score": float(i)} for i in range(_PAGE_SIZE)]
        page2 = [{"score": float(i)} for i in range(_PAGE_SIZE, _PAGE_SIZE * 2)]
        page3 = [{"score": float(i)} for i in range(_PAGE_SIZE * 2, _PAGE_SIZE * 2 + _PAGE_SIZE // 2)]
        mock_client.get_records_by_tql.side_effect = [page1, page2, page3]

        dfs = list(sampler.raw_dataset())

        mock_client.get_chain_metrics.assert_not_called()
        assert len(dfs) == 3
        assert len(dfs[0]) == _PAGE_SIZE
        assert len(dfs[1]) == _PAGE_SIZE
        assert len(dfs[2]) == _PAGE_SIZE // 2

    def test_stops_early_on_short_page(self, sampler, mock_client):
        sampler.sample_config = SampleConfig()
        mock_client.get_records_by_tql.return_value = [{"score": float(i)} for i in range(5)]

        dfs = list(sampler.raw_dataset())

        mock_client.get_chain_metrics.assert_not_called()
        assert mock_client.get_records_by_tql.call_count == 1
        assert len(dfs) == 1
        assert len(dfs[0]) == 5

    def test_get_dataset_delegates_to_raw_dataset(self, sampler):
        sentinel = Mock()
        with patch.object(
            type(sampler),
            "raw_dataset",
            new_callable=PropertyMock,
            return_value=sentinel,
        ):
            result = sampler.get_dataset()

        assert result is sentinel


class TestBurstIQSamplerFetchSampleData:
    def _patch_raw(self, sampler, df):
        return patch.object(
            type(sampler),
            "raw_dataset",
            new_callable=PropertyMock,
            return_value=lambda: iter([df]),
        )

    def test_respects_sample_limit(self, sampler):
        df = pd.DataFrame({"score": list(range(10)), "age": list(range(10))})
        sampler.sample_limit = 3
        cols = [
            SQALikeColumn(name="score", type=DataType.DOUBLE),
            SQALikeColumn(name="age", type=DataType.INT),
        ]
        with self._patch_raw(sampler, df):
            result = sampler.fetch_sample_data(cols)

        assert len(result.rows) == 3

    def test_filters_to_requested_columns_only(self, sampler):
        df = pd.DataFrame({"score": [1.0, 2.0], "age": [10, 20]})
        cols = [SQALikeColumn(name="score", type=DataType.DOUBLE)]
        with self._patch_raw(sampler, df):
            result = sampler.fetch_sample_data(cols)

        col_names = [c.root for c in result.columns]
        assert col_names == ["score"]
        assert "age" not in col_names

    def test_skips_columns_absent_from_dataframe(self, sampler):
        df = pd.DataFrame({"score": [1.0]})
        cols = [
            SQALikeColumn(name="score", type=DataType.DOUBLE),
            SQALikeColumn(name="missing_col", type=DataType.STRING),
        ]
        with self._patch_raw(sampler, df):
            result = sampler.fetch_sample_data(cols)

        col_names = [c.root for c in result.columns]
        assert "score" in col_names
        assert "missing_col" not in col_names

    def test_empty_dataframe_returns_empty_tabledata(self, sampler):
        cols = [SQALikeColumn(name="score", type=DataType.DOUBLE)]
        with self._patch_raw(sampler, pd.DataFrame()):
            result = sampler.fetch_sample_data(cols)

        assert result.rows == []

    def test_truncates_oversized_cell_values(self, sampler):
        oversized = "x" * (SAMPLE_DATA_MAX_CELL_LENGTH + 100)
        df = pd.DataFrame({"score": [oversized]})
        cols = [SQALikeColumn(name="score", type=DataType.STRING)]
        with self._patch_raw(sampler, df):
            result = sampler.fetch_sample_data(cols)

        assert len(result.rows[0][0]) == SAMPLE_DATA_MAX_CELL_LENGTH

    def test_partial_rows_kept_only_fully_empty_dropped(self, sampler):
        # BurstIQ omits fields per record, so rows have gaps. dropna(how="all")
        # keeps partial rows; a base dropna() would drop them all and collapse
        # the sample to almost nothing (the "4 rows" regression).
        df = pd.DataFrame({"score": [1.0, None, None], "age": [None, 20, None]})
        cols = [
            SQALikeColumn(name="score", type=DataType.DOUBLE),
            SQALikeColumn(name="age", type=DataType.INT),
        ]
        with self._patch_raw(sampler, df):
            result = sampler.fetch_sample_data(cols)

        assert len(result.rows) == 2

    def test_missing_cells_become_none_not_nan(self, sampler):
        # BurstIQ gaps arrive as NaN; they must serialize as null, not "nan".
        df = pd.DataFrame({"score": [1.0, None], "age": [None, 20]})
        cols = [
            SQALikeColumn(name="score", type=DataType.DOUBLE),
            SQALikeColumn(name="age", type=DataType.INT),
        ]
        with self._patch_raw(sampler, df):
            result = sampler.fetch_sample_data(cols)

        assert result.rows[0][1] is None
        assert result.rows[1][0] is None
        flat = [cell for row in result.rows for cell in row]
        assert not any(isinstance(c, float) and math.isnan(c) for c in flat)
        assert "nan" not in [str(c).lower() for c in flat]


class TestBurstIQSamplerCastDataframe:
    def test_numeric_column_cast_to_float(self, sampler):
        df = pd.DataFrame({"score": ["1.5", "2.5", "3.5"]})
        result = sampler._cast_dataframe(df)

        assert pd.api.types.is_numeric_dtype(result["score"])

    def test_scientific_notation_string_parsed(self, sampler):
        df = pd.DataFrame({"score": ["9.87E+08", "1.23E+06"]})
        result = sampler._cast_dataframe(df)

        assert abs(result["score"].iloc[0] - 987_000_000.0) < 1.0
        assert abs(result["score"].iloc[1] - 1_230_000.0) < 1.0

    def test_unparseable_numeric_becomes_nan(self, sampler):
        df = pd.DataFrame({"age": ["not_a_number", "42"]})
        result = sampler._cast_dataframe(df)

        assert math.isnan(result["age"].iloc[0])
        assert result["age"].iloc[1] == 42.0

    def test_datetime_column_parsed_to_utc(self, sampler):
        df = pd.DataFrame({"created_at": ["2024-01-01", "2024-06-15"]})
        result = sampler._cast_dataframe(df)

        assert hasattr(result["created_at"].dtype, "tz")
        assert str(result["created_at"].dtype) == "datetime64[ns, UTC]"

    def test_empty_dataframe_returns_unchanged(self, sampler):
        df = pd.DataFrame()
        result = sampler._cast_dataframe(df)

        assert result.empty

    def test_missing_column_in_df_silently_skipped(self, sampler):
        df = pd.DataFrame({"age": [10, 20, 30]})
        result = sampler._cast_dataframe(df)

        assert "score" not in result.columns
        assert list(result["age"]) == [10, 20, 30]

    def test_non_entity_column_left_untouched(self, sampler):
        df = pd.DataFrame({"extra": ["hello", "world"]})
        result = sampler._cast_dataframe(df)

        assert result["extra"].iloc[0] == "hello"
        assert result["extra"].dtype == object


class TestBurstIQSamplerFallbacks:
    def test_rdn_sample_from_user_query_returns_callable(self, sampler):
        sentinel = Mock()
        with patch.object(
            type(sampler),
            "raw_dataset",
            new_callable=PropertyMock,
            return_value=sentinel,
        ):
            result = sampler._rdn_sample_from_user_query()

        assert callable(result)

    def test_fetch_sample_data_from_user_query_returns_table_data(self, sampler):
        df = pd.DataFrame({"score": [1.0, 2.0]})
        sampler.sample_query = "score > 0"
        with patch.object(
            type(sampler),
            "raw_dataset",
            new_callable=PropertyMock,
            return_value=lambda: iter([df]),
        ):
            result = sampler._fetch_sample_data_from_user_query()

        assert isinstance(result, TableData)
