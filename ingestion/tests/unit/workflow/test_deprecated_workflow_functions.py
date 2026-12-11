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
Validate the deprecated functions still work.
"""

import logging

from metadata.workflow.workflow_output_handler import print_init_error, print_status

from .test_base_workflow import SimpleWorkflow, config  # noqa: TID252


# TODO: remove after the print_status and print_init_error functions are removed in Release 1.6
class TestDeprecatedSimpleWorkflow:
    def test_workflow_print_status(self, caplog):
        workflow = SimpleWorkflow(config=config)
        workflow.execute()
        caplog.clear()
        with caplog.at_level(logging.DEBUG):
            print_status(workflow)

        assert "[print_status] will be deprecated in the release [1.6]" in caplog.text
        assert "Workflow Success %: 90.0" in caplog.text

    def test_workflow_print_init_error(self, caplog):
        with caplog.at_level(logging.DEBUG):
            print_init_error(Exception("init boom"), config.model_dump())

        assert "[print_init_error] will be deprecated in the release [1.6]" in caplog.text
        assert "init boom" in caplog.text
