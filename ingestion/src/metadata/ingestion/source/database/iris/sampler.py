#  Copyright 2025 OpenMetadata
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
The IRIS sampler (ADR:2026-12-17-iris-access-gaps-and-unsupported-features-are-warnings-never-failures).

IRIS rejects every delimited CTE name and IRIS SQL has no random function. The sampler builds its queries with the
base sampler's code and changes only what IRIS needs: CTE names that are valid unquoted identifiers, row-count
sampling without randomization, and no percentage sampling. It adds no SQL of its own.

Unsupported requests are reported once per run as IRIS-PROFILER-UNSUPPORTED warnings, logged through
ingestion_logger() so that the step's own warning handler records them in the step's status. A table
that cannot be sampled is skipped by raising IrisSamplingSkippedError from the constructor, the only point where
OpenMetadata 2.1.1 lets a sampler skip a table without a substitute result.
"""

from weakref import WeakKeyDictionary

from sqlalchemy import select
from sqlalchemy.exc import DBAPIError

from metadata.generated.schema.type.basic import ProfileSampleType
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.database.iris.dedup import first_report
from metadata.sampler.sqlalchemy.sampler import SQASampler
from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()

UNSUPPORTED = "IRIS-PROFILER-UNSUPPORTED"
NO_RANDOM = "no random function"
PRIVILEGE_REFUSED = "<-99>"  # IRIS: [SQLCODE: <-99>:<Privilege violation>]

# What was already reported in a run. A workflow's samplers and test-suite interfaces share its OpenMetadata client,
# and a new workflow has a new client, so the client identifies the run. Each set is capped
# (ADR:2026-12-19-iris-warning-dedup-sets-are-capped-at-1000-keys).
_REPORTED: "WeakKeyDictionary[object, set[str]]" = WeakKeyDictionary()


class IrisSamplingSkippedError(Exception):
    """The table is not sampled on IRIS; the message is the reason, naming the table."""


def report_once(client, key: str, message: str) -> None:
    """Log one WARNING per run for `key`; the step's StatusWarningHandler records it in the status."""
    if first_report(_REPORTED.setdefault(client, set()), key):
        logger.warning(message)


def table_fqn(entity) -> str:
    """The entity's fully qualified name, else its name, else "unknown"."""
    fqn = getattr(entity, "fullyQualifiedName", None)
    name = fqn if fqn is not None else getattr(entity, "name", None)
    return model_str(name) if name is not None else "unknown"


class IrisSampler(SQASampler):
    """
    SQASampler with unquoted CTE names, no randomization and no percentage sampling.
    See ADR:2026-12-17-iris-access-gaps-and-unsupported-features-are-warnings-never-failures.
    """

    def __init__(self, *args, **kwargs):
        super().__init__(*args, **kwargs)
        try:
            self._check_readable()
            self._check_percentage()
        except IrisSamplingSkippedError:
            # Nobody closes a sampler whose constructor failed: release its engine (IRIS Community has few licenses).
            self.connection.dispose()
            raise
        # A user sample query is never randomized by the base sampler, so only a configured sample is reported.
        if self.sample_config.randomizedSample is True and self.applies_sampling and not self.sample_query:
            report_once(
                self.ometa_client,
                "randomized",
                f"{UNSUPPORTED}: randomized sampling is not supported on IRIS ({NO_RANDOM}); rows were taken in IRIS's "
                f"order instead (first seen on {table_fqn(self.entity)})",
            )
        if self.sample_config.randomizedSample is True:
            # The base sampler orders by ModuloFn(RandomNumFn(), ...) when randomized; IRIS has no random function.
            self.sample_config = self.sample_config.model_copy(update={"randomizedSample": False})

    def _check_percentage(self) -> None:
        """
        Percentage sampling below 100% needs a random function: skip the table, with one warning per run.
        A table whose profile query supplies the rows is never skipped
        (ADR:2026-12-19-an-iris-profile-query-wins-over-a-percentage-sample).
        """
        if self.sample_query:
            return  # the base sampler reads the rows from the query and never applies a percentage
        static = self._resolve_sample_config
        if (
            static is not None
            and static.profileSampleType == ProfileSampleType.PERCENTAGE
            and static.profileSample
            and static.profileSample < 100
        ):
            report_once(
                self.ometa_client,
                "percentage",
                f"{UNSUPPORTED}: percentage sampling is not supported on IRIS ({NO_RANDOM}); set a row-count "
                f"sample instead. {table_fqn(self.entity)} was not profiled",
            )
            raise IrisSamplingSkippedError(
                f"{UNSUPPORTED}: percentage sampling is not supported on IRIS ({NO_RANDOM}); "
                f"{table_fqn(self.entity)} was not profiled"
            )

    def _check_readable(self) -> None:
        """
        Skip a table whose cataloged columns the login cannot read, before any metric or test
        query, with one IRIS-ACCESS warning (the form of the other access warnings) instead of one failure per metric. The check reads no
        rows (TOP 0) and uses the cataloged columns, so a column-level grant is checked on what was cataloged. Only a
        privilege refusal skips the table; any other error is raised.
        """
        dataset = self.raw_dataset
        if dataset is None:
            # Never skip silently: without a dataset there is nothing to check, and nothing to profile either.
            raise ValueError(f"Cannot check that {table_fqn(self.entity)} is readable: the sampler has no dataset")
        table = dataset.__table__
        statement = select(*table.columns).limit(0)
        try:
            with self.session_factory() as session:
                session.execute(statement)
        except DBAPIError as exc:
            reason = str(getattr(exc, "orig", None) or exc).strip()
            if PRIVILEGE_REFUSED not in reason:
                raise
            first_line = reason.splitlines()[0]
            message = f"IRIS-ACCESS: cannot read profile of {table.schema}.{table.name}: {first_line}"
            report_once(self.ometa_client, f"access:{table_fqn(self.entity)}", message)
            raise IrisSamplingSkippedError(message) from exc

    @classmethod
    def is_skippable_sampling_error(cls, exc: Exception) -> bool:
        """The sample-data step skips a table this sampler refused, with a warning instead of a failure."""
        return isinstance(exc, IrisSamplingSkippedError)

    def get_sampler_table_name(self) -> str:
        """IRIS rejects delimited CTE names; a digest starting with a digit would be quoted. Prefix a letter."""
        return "s" + super().get_sampler_table_name()
