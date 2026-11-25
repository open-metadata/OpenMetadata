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
"""Per-value metadata carried through Presidio's supported NLP-artifact boundary."""

from presidio_analyzer.nlp_engine import NlpArtifacts


class MappingKeyNlpArtifacts(NlpArtifacts):
    __slots__ = ("_mapping_keys",)

    def __init__(self, artifacts: NlpArtifacts, mapping_keys: tuple[str, ...]):
        # The base constructor recomputes keywords/scores and does not retain language.
        self.__dict__.update(artifacts.__dict__)
        self._mapping_keys = tuple(mapping_keys)

    @property
    def mapping_keys(self) -> tuple[str, ...]:
        return self._mapping_keys
