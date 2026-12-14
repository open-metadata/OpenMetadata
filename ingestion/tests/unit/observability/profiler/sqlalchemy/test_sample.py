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
Test Sample behavior
"""

import os
import struct
from decimal import Decimal
from unittest import TestCase
from unittest.mock import patch
from uuid import uuid4

from sqlalchemy import JSON, TEXT, Column, Integer, LargeBinary, Numeric, String, TypeDecorator, func, text
from sqlalchemy.dialects.postgresql import psycopg2
from sqlalchemy.orm import DeclarativeBase
from sqlalchemy.types import UserDefinedType

from metadata.generated.schema.entity.data.table import Column as EntityColumn
from metadata.generated.schema.entity.data.table import ColumnName, DataType, Table
from metadata.generated.schema.entity.services.connections.database.sqliteConnection import (
    SQLiteConnection,
    SQLiteScheme,
)
from metadata.generated.schema.entity.services.databaseService import DatabaseServiceType
from metadata.generated.schema.type.basic import ProfileSampleType
from metadata.generated.schema.type.samplingConfig import SampleConfigType
from metadata.generated.schema.type.staticSamplingConfig import StaticSamplingConfig
from metadata.profiler.interface.sqlalchemy.profiler_interface import (
    SQAProfilerInterface,
)
from metadata.profiler.metrics.registry import Metrics
from metadata.profiler.orm.converter.base import build_orm_col
from metadata.profiler.orm.registry import CustomTypes
from metadata.profiler.processor.core import Profiler
from metadata.sampler.models import (
    ProfileSampleConfig,
    SampleConfig,
)
from metadata.sampler.sampler_config import DatabaseSamplerConfig
from metadata.sampler.sqlalchemy.sampler import SQASampler


class Base(DeclarativeBase):
    pass


class User(Base):
    __tablename__ = "users"
    id = Column(Integer, primary_key=True)
    name = Column(String(256))
    fullname = Column(String(256))
    nickname = Column(String(256))
    comments = Column(TEXT)
    age = Column(Integer)


@patch.object(SQASampler, "build_table_orm", return_value=User)
class SampleTest(TestCase):
    """
    Run checks on different metrics
    """

    db_path = os.path.join(os.path.dirname(__file__), f"{os.path.splitext(__file__)[0]}.db")  # noqa: PTH118, PTH120, PTH122
    sqlite_conn = SQLiteConnection(
        scheme=SQLiteScheme.sqlite_pysqlite,
        databaseMode=db_path + "?check_same_thread=False",
    )

    table_entity = Table(
        id=uuid4(),
        name="user",
        columns=[
            EntityColumn(
                name=ColumnName("id"),
                dataType=DataType.INT,
            ),
            EntityColumn(
                name=ColumnName("name"),
                dataType=DataType.STRING,
            ),
            EntityColumn(
                name=ColumnName("fullname"),
                dataType=DataType.STRING,
            ),
            EntityColumn(
                name=ColumnName("nickname"),
                dataType=DataType.STRING,
            ),
            EntityColumn(
                name=ColumnName("comments"),
                dataType=DataType.STRING,
            ),
            EntityColumn(
                name=ColumnName("age"),
                dataType=DataType.INT,
            ),
        ],
    )

    @classmethod
    @patch.object(SQASampler, "build_table_orm", return_value=User)
    def setUpClass(cls, sampler_mock) -> None:
        """
        Prepare Ingredients
        """
        with patch.object(SQASampler, "build_table_orm", return_value=User):
            cls.sampler = SQASampler(
                service_connection_config=cls.sqlite_conn,
                ometa_client=None,
                entity=None,
                config=DatabaseSamplerConfig(
                    sample_config=SampleConfig(
                        profileSampleConfig=ProfileSampleConfig(
                            sampleConfigType=SampleConfigType.STATIC,
                            config=StaticSamplingConfig(profileSample=50.0),
                        )
                    )
                ),
            )
        cls.dataset = cls.sampler.get_dataset()
        cls.sqa_profiler_interface = SQAProfilerInterface(
            cls.sqlite_conn,
            None,
            cls.table_entity,
            None,
            cls.sampler,
            5,
            43200,
        )
        cls.engine = cls.sqa_profiler_interface.session.get_bind()
        cls.session = cls.sqa_profiler_interface.session

        with patch.object(SQASampler, "build_table_orm", return_value=User):
            cls.full_sampler = SQASampler(
                service_connection_config=cls.sqlite_conn,
                ometa_client=None,
                entity=None,
            )
        cls.full_sqa_profiler_interface = SQAProfilerInterface(
            cls.sqlite_conn,
            None,
            cls.table_entity,
            None,
            cls.full_sampler,
            5,
            43200,
        )

        User.__table__.create(bind=cls.engine)

        # Insert 30 rows
        for i in range(10):  # noqa: B007
            data = [
                User(
                    name="John",
                    fullname="John Doe",
                    nickname="johnny b goode",
                    comments="no comments",
                    age=30,
                ),
                User(
                    name="Jane",
                    fullname="Jone Doe",
                    nickname=None,
                    comments="maybe some comments",
                    age=31,
                ),
                User(
                    name="John",
                    fullname="John Doe",
                    nickname=None,
                    comments=None,
                    age=None,
                ),
            ]
            cls.session.add_all(data)
            cls.session.commit()

    def test_sampler(self, sampler_mock):
        """
        The random sampler should be able to
        generate a random subset of data
        """
        random_sample = self.sampler.get_dataset()
        res = self.session.query(func.count()).select_from(random_sample).first()
        assert res[0] < 30

    def test_sample_property(self, sampler_mock):
        """
        Sample property should be properly generated
        """

        dataset = self.sqa_profiler_interface.sampler.get_dataset()

        res = self.session.query(func.count()).select_from(dataset).first()
        assert res[0] < 30

    def test_table_row_count(self, sampler_mock):
        """
        Profile sample should be ignored in row count
        """

        table_count = Metrics.rowCount.value
        profiler = Profiler(
            table_count,
            profiler_interface=self.sqa_profiler_interface,
        )
        res = profiler.compute_metrics()._table_results
        assert res.get(Metrics.rowCount.name) == 30

    def test_random_sample_count(self, sampler_mock):
        """
        Check we can properly sample data.

        There's a random component, so we cannot ensure to always
        get 15 rows, but for sure we should get less than 30.
        """

        count = Metrics.valuesCount.value

        profiler = Profiler(count, profiler_interface=self.sqa_profiler_interface)
        res = profiler.compute_metrics()._column_results
        assert res.get(User.name.name)[Metrics.valuesCount.name] < 30

    def test_random_sample_histogram(self, sampler_mock):
        """
        Histogram should run correctly
        """
        hist = Metrics.histogram.value
        count = Metrics.valuesCount.value
        min = Metrics.min.value
        max = Metrics.max.value
        first_quartile = Metrics.firstQuartile.value
        third_quartile = Metrics.thirdQuartile.value
        iqr = Metrics.interQuartileRange.value

        profiler = Profiler(
            hist,
            count,
            min,
            max,
            first_quartile,
            third_quartile,
            iqr,
            profiler_interface=self.sqa_profiler_interface,
        )
        res = profiler.compute_metrics()._column_results

        # The sum of all frequencies should be sampled
        assert sum(res.get(User.id.name)[Metrics.histogram.name]["frequencies"]) < 30

        profiler = Profiler(
            hist,
            count,
            min,
            max,
            first_quartile,
            third_quartile,
            iqr,
            profiler_interface=self.full_sqa_profiler_interface,
        )
        res = profiler.compute_metrics()._column_results

        # The sum of all frequencies should be sampled
        assert sum(res.get(User.id.name)[Metrics.histogram.name]["frequencies"]) == 30.0

    def test_random_sample_unique_count(self, sampler_mock):
        """
        Unique count should run correctly
        """

        hist = Metrics.uniqueCount.value
        profiler = Profiler(
            hist,
            profiler_interface=self.sqa_profiler_interface,
        )
        res = profiler.compute_metrics()._column_results

        # As sampling can yield unique rows on small dataset validate we get a value
        assert res.get(User.name.name)[Metrics.uniqueCount.name] is not None

    def test_sample_data(self, sampler_mock):
        """
        We should be able to pick up sample data from the sampler
        """
        sample_data = self.full_sampler.fetch_sample_data()

        assert len(sample_data.columns) == 6
        assert len(sample_data.rows) == 30

        # Order matters, this is how we'll present the data
        names = [str(col.root) for col in sample_data.columns]
        assert names == ["id", "name", "fullname", "nickname", "comments", "age"]

    def test_sample_data_binary(self, sampler_mock):
        """
        We should be able to pick up sample data from the sampler
        """

        class UserBinary(Base):
            __tablename__ = "users_binary"
            id = Column(Integer, primary_key=True)
            name = Column(String(256))
            fullname = Column(String(256))
            nickname = Column(String(256))
            comments = Column(TEXT)
            age = Column(Integer)
            password_hash = Column(CustomTypes.BYTES.value)

        UserBinary.__table__.create(bind=self.engine)

        for i in range(10):  # noqa: B007
            data = [
                UserBinary(
                    name="John",
                    fullname="John Doe",
                    nickname="johnny b goode",
                    comments="no comments",
                    age=30,
                    password_hash=b"foo",
                ),
            ]

            self.session.add_all(data)
            self.session.commit()

        with patch.object(SQASampler, "build_table_orm", return_value=UserBinary):
            sampler = SQASampler(
                service_connection_config=self.sqlite_conn,
                ometa_client=None,
                entity=None,
            )

        sample_data = sampler.fetch_sample_data()

        assert len(sample_data.columns) == 7
        assert len(sample_data.rows) == 10

        names = [str(col.root) for col in sample_data.columns]
        assert names == [
            "id",
            "name",
            "fullname",
            "nickname",
            "comments",
            "age",
            "password_hash",
        ]

        assert type(sample_data.rows[0][6]) == str  # noqa: E721

        UserBinary.__table__.drop(bind=self.engine)

    def test_sample_from_user_query(self, sampler_mock):
        """
        Test sample data are returned based on user query
        """
        stmt = "SELECT id, name FROM users"
        with patch.object(SQASampler, "build_table_orm", return_value=User):
            sampler = SQASampler(
                service_connection_config=self.sqlite_conn,
                ometa_client=None,
                entity=None,
                config=DatabaseSamplerConfig(
                    sample_config=SampleConfig(
                        profileSampleConfig=ProfileSampleConfig(
                            sampleConfigType=SampleConfigType.STATIC,
                            config=StaticSamplingConfig(profileSample=50.0),
                        )
                    ),
                    sample_query=stmt,
                ),
            )
        sample_data = sampler.fetch_sample_data()

        assert len(sample_data.columns) == 2
        names = [col.root for col in sample_data.columns]
        assert names == ["id", "name"]

    def test_full_percentage_randomized_uses_sample_query(self, sampler_mock):
        """100% PERCENTAGE + randomizedSample=True should go through
        get_sample_query which adds ORDER BY on the random column."""
        with patch.object(SQASampler, "build_table_orm", return_value=User):
            sampler = SQASampler(
                service_connection_config=self.sqlite_conn,
                ometa_client=None,
                entity=None,
                config=DatabaseSamplerConfig(
                    sample_config=SampleConfig(
                        profileSampleConfig=ProfileSampleConfig(
                            sampleConfigType=SampleConfigType.STATIC,
                            config=StaticSamplingConfig(
                                profileSample=100,
                                profileSampleType=ProfileSampleType.PERCENTAGE,
                            ),
                        ),
                        randomizedSample=True,
                    ),
                    sample_data_count=5,
                ),
            )

        with patch.object(sampler, "get_sample_query", wraps=sampler.get_sample_query) as mock_gsq:
            sample_data = sampler.fetch_sample_data()
            assert mock_gsq.called
        assert [col.root for col in sample_data.columns] == ["id", "name", "fullname", "nickname", "comments", "age"]
        assert len(sample_data.rows) == 5

    def test_full_percentage_not_randomized_skips_sample_query(self, sampler_mock):
        """100% PERCENTAGE + randomizedSample=False should short-circuit
        to raw dataset and NOT call get_sample_query."""
        with patch.object(SQASampler, "build_table_orm", return_value=User):
            sampler = SQASampler(
                service_connection_config=self.sqlite_conn,
                ometa_client=None,
                entity=None,
                config=DatabaseSamplerConfig(
                    sample_config=SampleConfig(
                        profileSampleConfig=ProfileSampleConfig(
                            sampleConfigType=SampleConfigType.STATIC,
                            config=StaticSamplingConfig(
                                profileSample=100,
                                profileSampleType=ProfileSampleType.PERCENTAGE,
                            ),
                        ),
                        randomizedSample=False,
                    ),
                    sample_data_count=5,
                ),
            )

        with patch.object(sampler, "get_sample_query", wraps=sampler.get_sample_query) as mock_gsq:
            sample_data = sampler.fetch_sample_data()
            assert not mock_gsq.called
        assert sorted(row[0] for row in sample_data.rows) == [1, 2, 3, 4, 5]

    def test_full_percentage_none_randomized_skips_sample_query(self, sampler_mock):
        """100% PERCENTAGE + randomizedSample=None should short-circuit
        (only explicit True enables randomization)."""
        with patch.object(SQASampler, "build_table_orm", return_value=User):
            sampler = SQASampler(
                service_connection_config=self.sqlite_conn,
                ometa_client=None,
                entity=None,
                config=DatabaseSamplerConfig(
                    sample_config=SampleConfig(
                        profileSampleConfig=ProfileSampleConfig(
                            sampleConfigType=SampleConfigType.STATIC,
                            config=StaticSamplingConfig(
                                profileSample=100,
                                profileSampleType=ProfileSampleType.PERCENTAGE,
                            ),
                        ),
                        randomizedSample=None,
                    ),
                    sample_data_count=5,
                ),
            )

        with patch.object(sampler, "get_sample_query", wraps=sampler.get_sample_query) as mock_gsq:
            sample_data = sampler.fetch_sample_data()
            assert not mock_gsq.called
        assert sorted(row[0] for row in sample_data.rows) == [1, 2, 3, 4, 5]

    def test_randomized_true_produces_non_deterministic_rows(self, sampler_mock):
        """With randomizedSample=True at 100% PERCENTAGE, multiple
        fetch_sample_data calls should return rows in different orders."""
        with patch.object(SQASampler, "build_table_orm", return_value=User):
            sampler = SQASampler(
                service_connection_config=self.sqlite_conn,
                ometa_client=None,
                entity=None,
                config=DatabaseSamplerConfig(
                    sample_config=SampleConfig(
                        profileSampleConfig=ProfileSampleConfig(
                            sampleConfigType=SampleConfigType.STATIC,
                            config=StaticSamplingConfig(
                                profileSample=100,
                                profileSampleType=ProfileSampleType.PERCENTAGE,
                            ),
                        ),
                        randomizedSample=True,
                    ),
                    sample_data_count=5,
                ),
            )

        results = [sampler.fetch_sample_data().rows for _ in range(20)]
        assert any(results[i] != results[0] for i in range(1, len(results))), (
            "Expected non-deterministic row ordering with randomizedSample=True"
        )

    def test_randomized_false_produces_deterministic_rows(self, sampler_mock):
        """With randomizedSample=False at 100% PERCENTAGE, multiple
        fetch_sample_data calls should return rows in the same order."""
        with patch.object(SQASampler, "build_table_orm", return_value=User):
            sampler = SQASampler(
                service_connection_config=self.sqlite_conn,
                ometa_client=None,
                entity=None,
                config=DatabaseSamplerConfig(
                    sample_config=SampleConfig(
                        profileSampleConfig=ProfileSampleConfig(
                            sampleConfigType=SampleConfigType.STATIC,
                            config=StaticSamplingConfig(
                                profileSample=100,
                                profileSampleType=ProfileSampleType.PERCENTAGE,
                            ),
                        ),
                        randomizedSample=False,
                    ),
                    sample_data_count=5,
                ),
            )

        results = [sampler.fetch_sample_data().rows for _ in range(5)]
        assert all(results[i] == results[0] for i in range(1, len(results))), (
            "Expected deterministic row ordering with randomizedSample=False"
        )

    def test_user_query_samples_go_through_the_cell_hook(self, sampler_mock):
        """A profile query returns raw cells, which must get the same per-column processing as a regular sample."""

        class TaggingSampler(SQASampler):
            def _process_sample_value(self, column, value):
                return f"processed {value}" if column.name == "name" else value

        with patch.object(SQASampler, "build_table_orm", return_value=User):
            sampler = TaggingSampler(
                service_connection_config=self.sqlite_conn,
                ometa_client=None,
                entity=None,
                config=DatabaseSamplerConfig(sample_query="SELECT id, name AS NAME, upper(name) AS shout FROM users"),
            )
        sample_data = sampler.fetch_sample_data()
        assert [col.root for col in sample_data.columns] == ["id", "NAME", "shout"]
        assert sample_data.rows
        for row in sample_data.rows:
            assert isinstance(row[0], int)
            assert row[1].startswith("processed ")
            assert not row[2].startswith("processed ")

    def test_user_query_samples_convert_values_like_a_regular_sample(self, sampler_mock):
        """A profile query returns raw driver values, which must convert through the table column types."""

        class QueriedBinary(Base):
            __tablename__ = "queried_binary"
            id = Column(Integer, primary_key=True)
            password_hash = Column(CustomTypes.BYTES.value)

        QueriedBinary.__table__.create(bind=self.engine)
        try:
            self.session.add(QueriedBinary(id=1, password_hash=b"foo"))
            self.session.commit()
            samples = []
            for sample_query in (None, "SELECT id, password_hash, password_hash AS raw_hash FROM queried_binary"):
                with patch.object(SQASampler, "build_table_orm", return_value=QueriedBinary):
                    sampler = SQASampler(
                        service_connection_config=self.sqlite_conn,
                        ometa_client=None,
                        entity=None,
                        config=DatabaseSamplerConfig(sample_query=sample_query),
                    )
                samples.append(sampler.fetch_sample_data().rows)
            regular, queried = samples
            assert regular == [[1, "foo"]]
            assert queried == [[1, "foo", b"foo"]]
        finally:
            QueriedBinary.__table__.drop(bind=self.engine)

    def test_user_query_keeps_values_the_column_type_cannot_convert(self, sampler_mock):
        """A computed value named like a table column, but of another type, stays as the query returned it."""

        class QueriedAmount(Base):
            __tablename__ = "queried_amount"
            id = Column(Integer, primary_key=True)
            amount = Column(Numeric(10, 2))

        QueriedAmount.__table__.create(bind=self.engine)
        try:
            self.session.add(QueriedAmount(id=1, amount=1))
            self.session.commit()
            with patch.object(SQASampler, "build_table_orm", return_value=QueriedAmount):
                sampler = SQASampler(
                    service_connection_config=self.sqlite_conn,
                    ometa_client=None,
                    entity=None,
                    config=DatabaseSamplerConfig(
                        sample_query="SELECT id, 'not a number' AS amount FROM queried_amount"
                    ),
                )
            assert sampler.fetch_sample_data().rows == [[1, "not a number"]]
        finally:
            QueriedAmount.__table__.drop(bind=self.engine)

    def test_user_query_keeps_values_whose_conversion_raises_any_error(self, sampler_mock):
        """A processor can fail outside the usual conversion errors, as rowversion unpacking does on a short value."""

        class RowVersion(TypeDecorator):
            impl = LargeBinary
            cache_ok = True

            def process_result_value(self, value, dialect):
                return struct.unpack("@Q", value)[0]

        class QueriedVersion(Base):
            __tablename__ = "queried_version"
            id = Column(Integer, primary_key=True)
            version = Column(RowVersion)

        QueriedVersion.__table__.create(bind=self.engine)
        try:
            self.session.add(QueriedVersion(id=1, version=b"\x00" * 8))
            self.session.commit()
            with patch.object(SQASampler, "build_table_orm", return_value=QueriedVersion):
                sampler = SQASampler(
                    service_connection_config=self.sqlite_conn,
                    ometa_client=None,
                    entity=None,
                    config=DatabaseSamplerConfig(
                        sample_query="SELECT id, version, x'0102' AS VERSION FROM queried_version"
                    ),
                )
            assert sampler.fetch_sample_data().rows == [[1, 0, b"\x01\x02"]]
        finally:
            QueriedVersion.__table__.drop(bind=self.engine)

    def test_enum_samples_keep_values_the_column_type_does_not_list(self, sampler_mock):
        """An ENUM column maps to an Enum type that lists no values, so its lookup must not reject sampled values."""

        class QueriedEnum(Base):
            __tablename__ = "queried_enum"
            id = Column(Integer, primary_key=True)
            kind = build_orm_col(
                1,
                EntityColumn(name=ColumnName("kind"), dataType=DataType.ENUM),
                DatabaseServiceType.Mysql,
            )

        QueriedEnum.__table__.create(bind=self.engine)
        try:
            self.session.add(QueriedEnum(id=1, kind="gold"))
            self.session.commit()
            samples = []
            for sample_query in (None, "SELECT id, upper(kind) AS kind FROM queried_enum"):
                with patch.object(SQASampler, "build_table_orm", return_value=QueriedEnum):
                    sampler = SQASampler(
                        service_connection_config=self.sqlite_conn,
                        ometa_client=None,
                        entity=None,
                        config=DatabaseSamplerConfig(sample_query=sample_query),
                    )
                samples.append(sampler.fetch_sample_data().rows)
            assert samples == [[[1, "gold"]], [[1, "GOLD"]]]
        finally:
            QueriedEnum.__table__.drop(bind=self.engine)

    def test_user_query_keeps_raw_values_when_the_type_has_no_processor_for_the_dialect(self, sampler_mock):
        """A generic type can fail to build a processor for a dialect, as JSON does without a JSON deserializer."""

        class NoProcessorForDialect(UserDefinedType):
            cache_ok = True

            def get_col_spec(self, **kw):
                return "TEXT"

            def result_processor(self, dialect, coltype):
                raise AttributeError(f"{dialect.name} has no JSON deserializer")

        class QueriedDocument(Base):
            __tablename__ = "queried_document"
            id = Column(Integer, primary_key=True)
            doc = Column(NoProcessorForDialect)

        QueriedDocument.__table__.create(bind=self.engine)
        try:
            self.session.execute(text("INSERT INTO queried_document (id, doc) VALUES (1, '{\"a\": 1}')"))
            self.session.commit()
            with patch.object(SQASampler, "build_table_orm", return_value=QueriedDocument):
                sampler = SQASampler(
                    service_connection_config=self.sqlite_conn,
                    ometa_client=None,
                    entity=None,
                    config=DatabaseSamplerConfig(sample_query="SELECT id, doc FROM queried_document"),
                )
            assert sampler.fetch_sample_data().rows == [[1, '{"a": 1}']]
        finally:
            QueriedDocument.__table__.drop(bind=self.engine)

    def test_user_query_converts_through_the_dialect_type_like_a_regular_sample(self, sampler_mock):
        """psycopg2 decodes JSON itself, so the generic JSON processor would decode a JSON string value twice."""
        sampler = SQASampler(
            service_connection_config=self.sqlite_conn,
            ometa_client=None,
            entity=None,
            config=DatabaseSamplerConfig(sample_query="SELECT 1"),
        )
        document, amount = Column("doc", JSON), Column("amount", Numeric(10, 2))
        dialect = psycopg2.dialect()
        jsonb_processor = sampler._result_processor(document, dialect, 3802)
        numeric_processor = sampler._result_processor(amount, dialect, 1700)
        assert sampler._user_query_cell(document, jsonb_processor, "123") == "123"
        assert sampler._user_query_cell(amount, numeric_processor, Decimal("1.50")) == Decimal("1.50")

    def test_user_query_matches_columns_by_exact_name_before_case(self, sampler_mock):
        """A table can hold columns whose names differ only in case."""
        lower, upper = Column("id", Integer), Column("ID", String)
        assert SQASampler._matching_column("ID", {"id": lower, "ID": upper}) is upper
        assert SQASampler._matching_column("id", {"id": lower, "ID": upper}) is lower
        assert SQASampler._matching_column("Id", {"ID": upper}) is upper
        assert SQASampler._matching_column("total", {"id": lower}) is None

    @classmethod
    def tearDownClass(cls) -> None:
        os.remove(cls.db_path)  # noqa: PTH107
        return super().tearDownClass()
