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
Lineage Source Module
"""

import csv
import multiprocessing
import os
import time
import traceback
from abc import ABC
from collections.abc import Callable, Iterable, Iterator
from multiprocessing import Process, Queue
from threading import Thread
from typing import Any

import networkx as nx
from sqlalchemy import text
from sqlalchemy.exc import SQLAlchemyError

from metadata.generated.schema.api.data.createQuery import CreateQueryRequest
from metadata.generated.schema.api.lineage.addLineage import AddLineageRequest
from metadata.generated.schema.entity.data.table import Table
from metadata.generated.schema.type.basic import Uuid
from metadata.generated.schema.type.entityLineage import (
    ColumnLineage,
    EntitiesEdge,
    LineageDetails,
    Source,
)
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.generated.schema.type.tableQuery import TableQuery
from metadata.ingestion.api.models import Either
from metadata.ingestion.lineage.models import ConnectionTypeDialectMapper, Dialect
from metadata.ingestion.lineage.sql_lineage import (
    get_column_fqn,
    get_lineage_by_graph,
    get_lineage_by_procedure_graph,
)
from metadata.ingestion.models.ometa_lineage import OMetaDeleteLineageRequest
from metadata.ingestion.models.topology import Queue as TopologyQueue
from metadata.ingestion.source.database.lineage_processors import (
    process_chunk_in_subprocess,
    query_lineage_processor,
    view_lineage_processor,
)
from metadata.ingestion.source.database.query_parser_source import QueryParserSource
from metadata.ingestion.source.models import TableView
from metadata.utils import fqn
from metadata.utils.db_utils import ViewLineageExtension, ViewLineageParserFactory
from metadata.utils.filters import filter_by_database, filter_by_schema, filter_by_table
from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()


CHUNK_SIZE = 200

QUERY_PROCESSING_TIMEOUT = 300
PROCESS_TIMEOUT = CHUNK_SIZE * QUERY_PROCESSING_TIMEOUT

MAX_ACTIVE_TIMED_OUT_THREADS = 10

LineageSourceRecord = Either[AddLineageRequest | CreateQueryRequest] | Either[OMetaDeleteLineageRequest]


class LineageSource(QueryParserSource, ABC):
    """
    This is the base source to handle Lineage-only ingestion.

    We will still use TableQuery as the data, but only fill up those elements
    that are truly required for the lineage use case, such as:
    - query
    - service
    - database
    - schema
    """

    dialect: Dialect

    @staticmethod
    def generate_lineage_with_processes(  # noqa: C901
        producer_fn: Callable[[], Iterable[Any]],
        processor_fn: Callable[[Any, Queue], None],
        args: tuple[Any, ...],
        chunk_size: int = CHUNK_SIZE,
        processor_timeout: int = PROCESS_TIMEOUT,
        max_threads: int = MAX_ACTIVE_TIMED_OUT_THREADS,
    ):
        """
        Process data in separate processes with timeout control.

        Args:
            producer_fn: Function that yields data chunks
            processor_fn: Function that processes data and adds results to the queue
            chunk_size: Size of chunks to process
            processor_timeout: Maximum time in seconds to wait for a processor process
        """
        # TODO: We are not using multiprocessing yet since processes don't share
        # the objects natively and creates separate copies. That will break the
        # graph functionality for temporary lineage processing. Need to find a
        # better solution for handling shared graphs or pulling graph update states
        # to parent process.
        # + It causes log level to be not applied correctly. For reference, if parent
        # process is running with log level debug the child processes will have
        # unset log level.
        # from metadata.utils.helpers import can_spawn_child_process
        #
        # multiprocessing_supported = can_spawn_child_process()
        multiprocessing_supported = False

        if multiprocessing_supported:
            max_processes = min(multiprocessing.cpu_count(), 8)  # Limit to 8 or available CPUs whichever minimum
            logger.info(f"Starting lineage processing with `{max_processes}` maximum processes")
        else:
            logger.debug(
                "Current process cannot spawn child processes. Lineage processing will"
                " be performed in the same process with multithreading."
            )
            max_processes = max_threads
            logger.info(f"Starting lineage processing with `{max_processes}` maximum threads")

        def chunk_generator():
            """Group items from producer into chunks of specified size."""
            chunk_index = 1
            temp_chunk = []
            for item in producer_fn():
                temp_chunk.append(item)
                if len(temp_chunk) >= chunk_size:
                    logger.debug(f"Processing chunk {chunk_index}: size={len(temp_chunk)}")
                    yield temp_chunk
                    temp_chunk = []
                    chunk_index += 1
            if temp_chunk:
                logger.debug(f"Processing final chunk {chunk_index}: size={len(temp_chunk)}")
                yield temp_chunk

        # Use appropriate queue type based on processing mode
        if multiprocessing_supported:
            queue = Queue()  # multiprocessing.Queue for processes
        else:
            queue = TopologyQueue()  # TopologyQueue wrapper for threads

        # Create chunk iterator and tracking
        chunk_iter = iter(chunk_generator())
        chunks_exhausted = False

        active_processes = []
        process_start_times = {}
        completed_chunks = 0
        remaining_chunks = 0
        total_started_processes = 0
        active_timed_out_threads = []

        def start_next_process():
            """Start the next pending process if available."""
            nonlocal total_started_processes

            # Try to get the next chunk for next time
            try:
                chunk = next(chunk_iter)
            except StopIteration:
                # No more chunks to process
                return False

            # Use billiard.Process to handle the multiprocessing instead of the
            # multiprocessing.Process since spawning child process from daemon
            # process is not supported in Airflow 2+.
            # Billiard is a fork of multiprocessing that is compatible with Airflow
            # and recommended by the Airflow team.
            # ref: https://github.com/apache/airflow/issues/14896
            total_started_processes += 1
            if multiprocessing_supported:
                process = Process(
                    target=process_chunk_in_subprocess,
                    args=(chunk, processor_fn, queue, *args),
                )
            else:
                process = Thread(
                    target=process_chunk_in_subprocess,
                    args=(chunk, processor_fn, queue, *args),
                    daemon=True,
                )
            process_start_times[process.name] = time.time()
            process.start()
            logger.debug(
                f"Started lineage process {process.name} for chunk {total_started_processes} "
                f"(active: {len(active_processes) + 1}/{max_processes}, chunk_size: {len(chunk)})"
            )
            active_processes.append(process)

            return True

        # Process requests from the queue and check for completed or timed-out processes
        def queue_has_items():
            """Check if queue has items based on queue type."""
            if multiprocessing_supported:
                return not queue.empty()
            else:  # noqa: RET505
                return queue.has_tasks()

        def process_queue_items():
            """Process items from queue based on queue type."""
            while queue_has_items():
                if multiprocessing_supported:
                    yield queue.get_nowait()
                else:
                    yield from queue.process()

        while active_processes or not chunks_exhausted or queue_has_items():
            # Process any available requests from the queue
            try:
                yield from process_queue_items()
            except Exception as exc:
                logger.error(f"Error processing queue: {exc}")
                logger.debug(traceback.format_exc())

            # Check for completed or timed-out processes
            still_active = []
            for process in active_processes:
                if process.is_alive():
                    # Check if the process has timed out
                    if time.time() - process_start_times[process.name] > processor_timeout:
                        if multiprocessing_supported:
                            logger.warning(f"Process {process.name} timed out after {processor_timeout}s")
                            process.terminate()  # Force terminate the timed out process
                        else:
                            logger.warning(f"Thread {process.name} timed out after {processor_timeout}s")
                            active_timed_out_threads.append(process)
                        completed_chunks += 1
                    else:
                        still_active.append(process)
                else:
                    # Clean up completed process
                    process.join()
                    completed_chunks += 1
                    runtime = time.time() - process_start_times[process.name]
                    logger.debug(
                        f"Lineage process {process.name} completed successfully "
                        f"(runtime: {runtime:.1f}s, progress: {completed_chunks}/{total_started_processes})"
                    )

            # check if any of the active_timed_out_threads are completed
            active_timed_out_threads = [thread for thread in active_timed_out_threads if thread.is_alive()]

            # check if there are more than MAX_ACTIVE_TIMED_OUT_THREADS
            if len(active_timed_out_threads) > MAX_ACTIVE_TIMED_OUT_THREADS:
                remaining_chunks = sum(1 for _ in chunk_iter)
                logger.error(
                    f"There are more than {MAX_ACTIVE_TIMED_OUT_THREADS} active timed out threads, "
                    f"skipping remaining {remaining_chunks}/{completed_chunks + remaining_chunks} chunks. "
                )
                break

            active_processes = still_active

            # Start initial/next processes to fill available slots
            while len(active_processes) < max_processes:
                if start_next_process():
                    continue
                chunks_exhausted = True
                break

            # Small pause to prevent CPU spinning
            if active_processes or not chunks_exhausted:
                time.sleep(0.1)

        # Final check for any remaining queue requests
        try:
            yield from process_queue_items()
        except Exception as exc:
            logger.error(f"Error processing queue: {exc}")
            logger.debug(traceback.format_exc())

        logger.info(
            f"Lineage processing completed with {completed_chunks}/{completed_chunks + remaining_chunks} chunks processed"
        )

    def yield_table_queries_from_logs(self) -> Iterator[TableQuery]:
        """
        Method to handle the usage from query logs
        """
        try:
            query_log_path = self.source_config.queryLogFilePath  # pyright: ignore[reportAttributeAccessIssue]
            if os.path.isfile(query_log_path):  # noqa: PTH113
                file_paths = [query_log_path]
            elif os.path.isdir(query_log_path):  # noqa: PTH112
                file_paths = [os.path.join(query_log_path, f) for f in os.listdir(query_log_path) if f.endswith(".csv")]  # noqa: PTH118, PTH208
            else:
                raise ValueError(f"{query_log_path} is neither a file nor a directory.")  # noqa: TRY301

            for file_path in file_paths:
                with open(file_path, "r", encoding="utf-8") as file:  # noqa: PTH123
                    for row in csv.DictReader(file):
                        query_dict = dict(row)
                        yield TableQuery(
                            query=query_dict["query_text"],
                            databaseName=self.get_database_name(query_dict),
                            serviceName=self.config.serviceName,
                            databaseSchema=self.get_schema_name(query_dict),
                        )
        except Exception as err:
            logger.debug(traceback.format_exc())
            logger.warning(f"Failed to read queries form log file due to: {err}")

    def yield_table_query(self) -> Iterator[TableQuery]:
        """
        Given an engine, iterate over the query results to
        yield a TableQuery with query parsing info
        """
        for engine in self.get_engine():
            # Built outside the guard below: a failure here is a bug in the source's
            # statement builder, not an unreachable engine, and must not be reported
            # as a skipped connection.
            sql_statement = self.get_sql_statement(
                start_time=self.start,
                end_time=self.end,
            )
            logger.debug(f"Executing lineage query: {sql_statement}")
            try:
                with engine.connect() as conn:  # pyright: ignore[reportOptionalMemberAccess]
                    rows = conn.execute(text(sql_statement))
                    row_count = 0
                    for row in rows:
                        row_count += 1
                        query_dict = row._asdict() if hasattr(row, "_asdict") else row
                        try:
                            query_dict.update({k.lower(): v for k, v in query_dict.items()})
                            yield TableQuery(
                                dialect=self.dialect.value,
                                query=query_dict["query_text"],
                                databaseName=self.get_database_name(query_dict),
                                serviceName=self.config.serviceName,  # pyright: ignore[reportArgumentType]
                                databaseSchema=self.get_schema_name(query_dict),
                            )
                        except Exception as exc:
                            logger.debug(traceback.format_exc())
                            logger.warning(f"Error processing query_dict {query_dict}: {exc}")
                    logger.info(f"Processed {row_count} query log entries for lineage")
                    self.warn_if_query_log_truncated(row_count, "lineage")
            # Narrowed: SQLAlchemy wraps driver failures, but mssql+pytds leaks raw
            # OSError subclasses on connect (socket.gaierror, TimeoutError) - the same
            # types NETWORK_ERRORS matches. A KeyError/AttributeError here is a code
            # bug and must keep propagating.
            except (SQLAlchemyError, OSError) as exc:
                logger.debug(traceback.format_exc())
                logger.warning("Failed to fetch lineage query log from a connection, skipping it: %s", exc)

    def get_table_query(self) -> Iterator[TableQuery]:
        """
        If queryLogFilePath available in config iterate through log file
        otherwise execute the sql query to fetch TableQuery data.
        This is a simplified version of the UsageSource query parsing.
        """
        if self.config.sourceConfig.config.queryLogFilePath:  # pyright: ignore[reportAttributeAccessIssue]
            yield from self.yield_table_queries_from_logs()
        elif self.source_config.queryHistoryTable:  # pyright: ignore[reportAttributeAccessIssue, reportOptionalMemberAccess]
            yield from self.yield_table_query_from_history_table()
        else:
            logger.info(f"Scanning query logs for {self.start.date()} - {self.end.date()}")
            yield from self.yield_table_query()

    def yield_table_query_from_history_table(self) -> Iterator[TableQuery]:
        for row in self.yield_query_history_table_rows(self.start, self.end):
            try:
                yield TableQuery(
                    dialect=self.dialect.value,
                    query=row["query_text"],
                    databaseName=self.get_database_name(row),
                    serviceName=self.config.serviceName,  # pyright: ignore[reportArgumentType]
                    databaseSchema=self.get_schema_name(row),
                )
            except Exception as exc:
                logger.debug(traceback.format_exc())
                logger.warning(f"Error processing query history row {row}: {exc}")

    def query_lineage_producer(self) -> Iterator[TableQuery]:
        """
        Retrieve queries to be fetched for lineage processing
        """
        return self.get_table_query()

    def yield_query_lineage(
        self,
    ) -> Iterable[Either[AddLineageRequest | CreateQueryRequest]]:
        """
        Based on the query logs, prepare the lineage
        and send it to the sink
        """
        logger.info("Processing Query Lineage")
        connection_type = str(self.service_connection.type.value)
        self.dialect = ConnectionTypeDialectMapper.dialect_of(connection_type)

        result_limit = self.source_config.resultLimit  # pyright: ignore[reportOptionalMemberAccess, reportAttributeAccessIssue]
        if result_limit is not None:
            self.progress_tracking.manual.seed_scope_total("Queries", "run", result_limit)
        produced = 0

        def producer_fn():
            nonlocal produced
            for table_query in self.query_lineage_producer():
                produced += 1
                self.progress_tracking.manual.track("Queries")
                yield table_query

        processor_fn = query_lineage_processor
        args = (
            self.metadata,
            self.dialect,
            self.graph,
            self.source_config.processCrossDatabaseLineage,  # pyright: ignore[reportAttributeAccessIssue]
            self.source_config.crossDatabaseServiceNames,  # pyright: ignore[reportAttributeAccessIssue]
            self.source_config.parsingTimeoutLimit,  # pyright: ignore[reportAttributeAccessIssue]
            self.config.serviceName,
            self.get_query_parser_type(),
        )
        yield from self.generate_lineage_with_processes(
            producer_fn,
            processor_fn,
            args,
            max_threads=self.source_config.threads,  # pyright: ignore[reportAttributeAccessIssue]
        )
        self.progress_tracking.manual.reconcile_scope_total("Queries", "run", produced)

    def view_lineage_producer(self) -> Iterable[TableView]:
        """
        Get the view definition from ES
        """
        for view in self.metadata.yield_es_view_def(
            service_name=self.config.serviceName,
            incremental=self.source_config.incrementalLineageProcessing,  # pyright: ignore[reportAttributeAccessIssue]
        ):
            if (
                filter_by_database(
                    self.source_config.databaseFilterPattern,  # pyright: ignore[reportAttributeAccessIssue]
                    fqn.unquote_name(view.db_name),
                )
                or filter_by_schema(
                    self.source_config.schemaFilterPattern,  # pyright: ignore[reportAttributeAccessIssue]
                    fqn.unquote_name(view.schema_name),
                )
                or filter_by_table(
                    self.source_config.tableFilterPattern,  # pyright: ignore[reportAttributeAccessIssue]
                    fqn.unquote_name(view.table_name),
                )
            ):
                self.status.filter(
                    view.table_name,
                    "View Filtered Out",
                )
                continue
            yield view

    def get_view_lineage_extension(self) -> ViewLineageExtension | None:
        """
        Extra view lineage this source contributes on top of what the SQL parsers report.

        Some dialects express an edge outside of the query itself -- a Clickhouse
        materialized view writes its rows into the table named by its `TO` clause -- and
        those connectors return the builder of that edge here.
        """
        return None

    def get_view_lineage_parser_factory(self) -> ViewLineageParserFactory | None:
        """Optional module-level parser factory, picklable for view lineage workers."""
        return None

    def yield_view_lineage(self) -> Iterable[Either[AddLineageRequest] | Either[OMetaDeleteLineageRequest]]:
        logger.info("Processing View Lineage")
        producer_fn = self.view_lineage_producer
        processor_fn = view_lineage_processor
        args = (
            self.metadata,
            self.config.serviceName,
            self.service_connection.type.value,
            self.source_config.processCrossDatabaseLineage,  # pyright: ignore[reportAttributeAccessIssue]
            self.source_config.crossDatabaseServiceNames,  # pyright: ignore[reportAttributeAccessIssue]
            self.source_config.parsingTimeoutLimit,  # pyright: ignore[reportAttributeAccessIssue]
            self.source_config.overrideViewLineage,  # pyright: ignore[reportAttributeAccessIssue]
            self.get_query_parser_type(),
            self.get_view_lineage_extension(),
            self.get_view_lineage_parser_factory(),
        )
        yield from self.generate_lineage_with_processes(
            producer_fn,
            processor_fn,
            args,
            max_threads=self.source_config.threads,  # pyright: ignore[reportAttributeAccessIssue]
        )

    def yield_procedure_lineage(
        self,
    ) -> Iterable[Either[AddLineageRequest | CreateQueryRequest]]:
        """
        By default stored   procedure lineage is not supported.
        """
        logger.info(f"Processing Procedure Lineage not supported for {str(self.service_connection.type.value)}")  # noqa: RUF010

    def get_column_lineage(self, from_table: Table, to_table: Table) -> list[ColumnLineage]:
        """
        Get the column lineage from the fields
        """
        try:
            column_lineage = []
            for column in from_table.columns:
                field = column.name.root
                from_column = get_column_fqn(table_entity=from_table, column=field)
                to_column = get_column_fqn(table_entity=to_table, column=field)
                if from_column and to_column:
                    column_lineage.append(ColumnLineage(fromColumns=[from_column], toColumn=to_column))

            return column_lineage  # noqa: TRY300
        except Exception as exc:
            logger.debug(f"Error to get column lineage: {exc}")
            logger.debug(traceback.format_exc())
        return []

    def get_add_cross_database_lineage_request(
        self,
        from_entity: Table,
        to_entity: Table,
        column_lineage: list[ColumnLineage] = None,  # noqa: RUF013
    ) -> Either[AddLineageRequest] | None:
        """
        Get the add cross database lineage request
        """
        if from_entity and to_entity:
            return Either(
                right=AddLineageRequest(
                    edge=EntitiesEdge(
                        fromEntity=EntityReference(id=Uuid(from_entity.id.root), type="table"),
                        toEntity=EntityReference(id=Uuid(to_entity.id.root), type="table"),
                        lineageDetails=LineageDetails(
                            source=Source.CrossDatabaseLineage,
                            columnsLineage=column_lineage,
                        ),
                    )
                )
            )

        return None

    def yield_cross_database_lineage(self) -> Iterable[Either[AddLineageRequest]]:
        """
        By default cross database lineage is not supported.
        """

    def _iter(self, *_, **__) -> Iterable[LineageSourceRecord]:
        """
        Based on the query logs, prepare the lineage
        and send it to the sink
        """
        if self.graph is None and self.source_config.enableTempTableLineage:  # pyright: ignore[reportAttributeAccessIssue]
            # Create a directed graph
            self.graph = nx.DiGraph()
        if self.procedure_graph_map is None and self.source_config.enableTempTableLineage:  # pyright: ignore[reportAttributeAccessIssue]
            # Create a dictionary to store the directed graph for each procedure
            self.procedure_graph_map = {}

        if self.source_config.processViewLineage:  # pyright: ignore[reportAttributeAccessIssue]
            yield from self.yield_view_lineage() or []
        if self.source_config.processStoredProcedureLineage:  # pyright: ignore[reportAttributeAccessIssue]
            yield from self.yield_procedure_lineage() or []
            yield from get_lineage_by_procedure_graph(
                procedure_graph_map=self.procedure_graph_map,
                metadata=self.metadata,
            )
        if self.source_config.processQueryLineage:  # pyright: ignore[reportAttributeAccessIssue]
            if hasattr(self.service_connection, "supportsLineageExtraction"):
                yield from self.yield_query_lineage() or []
                yield from get_lineage_by_graph(graph=self.graph, metadata=self.metadata)
            else:
                logger.warning(
                    f"Lineage extraction is not supported for {str(self.service_connection.type.value)} connection"  # noqa: RUF010
                )
        if self.source_config.processCrossDatabaseLineage and self.source_config.crossDatabaseServiceNames:  # pyright: ignore[reportAttributeAccessIssue]
            yield from self.yield_cross_database_lineage() or []
