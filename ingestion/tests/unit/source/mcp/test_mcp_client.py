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
Unit tests for MCP client module
"""

import json
import tempfile
from contextlib import asynccontextmanager
from unittest.mock import patch

import anyio
import pytest
from mcp import types
from mcp.server.lowlevel import Server

from metadata.ingestion.source.mcp.client import (
    MAX_LIST_PAGES,
    STDIO_TRANSPORT_REMOVED_MSG,
    McpClient,
    McpProtocolError,
    McpServerInfo,
    discover_servers_from_config_files,
    parse_claude_desktop_config,
    parse_vscode_config,
)


class TestMcpServerInfo:
    """Tests for McpServerInfo dataclass"""

    def test_default_values(self):
        server = McpServerInfo(name="test-server")
        assert server.name == "test-server"
        assert server.transport == "Stdio"
        assert server.command is None
        assert server.args is None
        assert server.env is None
        assert server.url is None
        assert server.api_key is None
        assert server.tools == []
        assert server.resources == []
        assert server.prompts == []

    def test_full_initialization(self):
        server = McpServerInfo(
            name="my-server",
            transport="SSE",
            command="npx",
            args=["-y", "server-package"],
            env={"MY_VAR": "test-value"},
            url="http://localhost:8080",
            api_key="test-api-key-00000",  # NOSONAR
        )
        assert server.name == "my-server"
        assert server.transport == "SSE"
        assert server.command == "npx"
        assert server.args == ["-y", "server-package"]
        assert server.env == {"MY_VAR": "test-value"}
        assert server.url == "http://localhost:8080"
        assert server.api_key == "test-api-key-00000"  # NOSONAR


class TestStdioTransportRemoved:
    """Stdio transport is not supported; connecting to a stdio server is rejected."""

    def test_stdio_connect_rejected(self):
        """A stdio server must fail to connect with a clear migration message."""
        server = McpServerInfo(
            name="local-stdio",
            transport="Stdio",
            command="npx",
            args=["-y", "@modelcontextprotocol/server-memory"],
        )
        client = McpClient(server_config=server)
        with pytest.raises(McpProtocolError) as exc_info:
            client.connect()
        message = str(exc_info.value)
        assert message == STDIO_TRANSPORT_REMOVED_MSG
        assert "no longer supported" in message
        assert "mcp-proxy" in message

    def test_stdio_transport_class_gone(self):
        """StdioTransport must no longer be importable."""
        import metadata.ingestion.source.mcp.client as client_module

        assert not hasattr(client_module, "StdioTransport")

    def test_unsupported_transport_rejected(self):
        client = McpClient(server_config=McpServerInfo(name="s", transport="carrier"))
        with pytest.raises(McpProtocolError) as exc_info:
            client.connect()
        assert "Unsupported transport" in str(exc_info.value)


def _server(fail_tools: bool = False) -> Server:
    """An in-process MCP server: two pages of tools, one resource and one prompt."""
    pages = {
        None: types.ListToolsResult(
            tools=[types.Tool(name="search", input_schema={"type": "object"})], next_cursor="page-2"
        ),
        "page-2": types.ListToolsResult(tools=[types.Tool(name="read", input_schema={"type": "object"})]),
    }

    async def list_tools(_ctx, params):
        if fail_tools:
            raise ValueError("tools unavailable")
        return pages[params.cursor if params else None]

    async def list_resources(_ctx, _params):
        return types.ListResourcesResult(
            resources=[types.Resource(uri="file:///notes.txt", name="notes", mime_type="text/plain")]
        )

    async def list_prompts(_ctx, _params):
        return types.ListPromptsResult(
            prompts=[types.Prompt(name="summarize", arguments=[types.PromptArgument(name="topic", required=True)])]
        )

    return Server(
        "stub",
        version="1.0",
        on_list_tools=list_tools,
        on_list_resources=list_resources,
        on_list_prompts=list_prompts,
    )


def _connected_client(server: Server) -> McpClient:
    client = McpClient(server_config=McpServerInfo(name="stub", transport="StreamableHTTP", url="http://stub.invalid"))
    client.connect()
    with patch.object(McpClient, "_server", return_value=server):
        client.initialize()
    return client


def _connected_client_with_timeouts(
    server: Server, *, connection_timeout: int = 30, initialization_timeout: int = 60
) -> McpClient:
    client = McpClient(
        server_config=McpServerInfo(name="stub", transport="StreamableHTTP", url="http://stub.invalid"),
        connection_timeout=connection_timeout,
        initialization_timeout=initialization_timeout,
    )
    client.connect()
    with patch.object(McpClient, "_server", return_value=server):
        client.initialize()
    return client


class TestMcpClientAgainstServer:
    """The SDK session end to end, against an in-process server instead of HTTP."""

    def test_reads_every_page_in_the_shape_the_converters_read(self):
        client = _connected_client(_server())
        try:
            tools = client.list_tools()
            resources = client.list_resources()
            prompts = client.list_prompts()
        finally:
            client.close()

        assert [tool["name"] for tool in tools] == ["search", "read"]
        assert tools[0]["inputSchema"] == {"type": "object"}
        assert resources == [{"name": "notes", "uri": "file:///notes.txt", "mimeType": "text/plain"}]
        assert prompts[0]["arguments"] == [{"name": "topic", "required": True}]
        assert client.server_config.server_info["name"] == "stub"
        assert client.server_config.server_info["protocolVersion"] == types.LATEST_PROTOCOL_VERSION
        assert client.server_config.tools == tools

    def test_a_server_that_never_stops_paging_is_read_up_to_the_cap(self):
        cursors = []

        async def list_tools(_ctx, params):
            cursors.append(params.cursor if params else None)
            tool = types.Tool(name=f"tool-{len(cursors)}", input_schema={"type": "object"})
            return types.ListToolsResult(tools=[tool], next_cursor=f"page-{len(cursors) + 1}")

        client = _connected_client(Server("endless", on_list_tools=list_tools))
        try:
            tools = client.list_tools()
        finally:
            client.close()

        assert len(cursors) == MAX_LIST_PAGES
        assert len(tools) == MAX_LIST_PAGES

    def test_a_repeated_cursor_stops_the_listing(self):
        calls = []

        async def list_tools(_ctx, _params):
            calls.append(1)
            return types.ListToolsResult(tools=[], next_cursor="same")

        client = _connected_client(Server("looping", on_list_tools=list_tools))
        try:
            client.list_tools()
        finally:
            client.close()

        assert len(calls) == 2

    def test_one_malformed_tool_fails_the_listing(self):
        # The SDK's server refuses to send a bad tool, so the reply is injected under the client.
        async def raw_reply(*_args, **_kwargs):
            return {
                "cacheScope": "private",
                "resultType": "complete",
                "ttlMs": 0,
                "tools": [{"name": "good", "inputSchema": {"type": "object"}}, {"name": "no-schema"}],
            }

        client = _connected_client(_server())
        try:
            with (
                patch.object(client._client.session._dispatcher, "send_raw_request", raw_reply),
                pytest.raises(McpProtocolError, match=r"1 validation error.*\ntools\.1\.inputSchema"),
            ):
                client.list_tools()
        finally:
            client.close()

    def test_a_failed_listing_is_a_protocol_error(self):
        client = _connected_client(_server(fail_tools=True))
        try:
            with pytest.raises(McpProtocolError, match="Failed to list tools"):
                client.list_tools()
        finally:
            client.close()


class TestTimeouts:
    """The initializationTimeout bounds the MCP handshake; connectionTimeout bounds list requests.

    The SDK Client receives read_timeout_seconds=initialization_timeout (the handshake runs inside
    Client.__aenter__ using the session's read timeout). List requests override per-call with
    connection_timeout, so the two knobs bound different phases as the schema describes.
    """

    def test_initialize_applies_initialization_timeout_to_sdk_session(self):
        """The SDK session's read timeout is initialization_timeout, not connection_timeout."""
        client = _connected_client_with_timeouts(_server(), connection_timeout=30, initialization_timeout=300)
        try:
            assert client._client.session._session_read_timeout_seconds == 300
        finally:
            client.close()

    def test_defaults_session_uses_initialization_not_connection_timeout(self):
        """With defaults (connection=30, initialization=60), the session reads 60, not 30."""
        client = _connected_client(_server())
        try:
            assert client.connection_timeout == 30
            assert client.initialization_timeout == 60
            assert client._client.session._session_read_timeout_seconds == 60
        finally:
            client.close()

    def test_list_requests_pass_connection_timeout_as_per_request_override(self):
        """List requests pass connection_timeout as request_read_timeout_seconds to send_request."""
        client = _connected_client_with_timeouts(_server(), connection_timeout=45, initialization_timeout=300)
        try:
            captured: list = []
            original_send_request = client._client.session.send_request

            async def spy_send_request(request, result_type, **kwargs):
                captured.append(kwargs.get("request_read_timeout_seconds"))
                return await original_send_request(request, result_type, **kwargs)

            with patch.object(client._client.session, "send_request", spy_send_request):
                client.list_tools()

            # The stub server paginates tools (two pages); every page must use connection_timeout.
            assert captured
            assert all(ct == 45 for ct in captured)
        finally:
            client.close()

    def test_list_requests_do_not_use_initialization_timeout(self):
        """The per-request override is connection_timeout, never initialization_timeout."""
        client = _connected_client_with_timeouts(_server(), connection_timeout=20, initialization_timeout=300)
        try:
            captured: list = []
            original_send_request = client._client.session.send_request

            async def spy_send_request(request, result_type, **kwargs):
                captured.append(kwargs.get("request_read_timeout_seconds"))
                return await original_send_request(request, result_type, **kwargs)

            with patch.object(client._client.session, "send_request", spy_send_request):
                client.list_resources()

            assert captured == [20]
            assert 300 not in captured
        finally:
            client.close()


class TestTransports:
    """The credential reaches the server on either transport."""

    def test_the_bearer_header_goes_on_both_transports(self):
        sent = {}

        @asynccontextmanager
        async def streamable_http_client(_url, http_client):
            sent["StreamableHTTP"] = http_client.headers.get("Authorization")
            yield None

        def sse_client(_url, headers, **_kwargs):
            sent["SSE"] = headers.get("Authorization")

        async def open_streamable(client):
            async with client._server():
                pass

        module = "metadata.ingestion.source.mcp.client"
        with (
            patch(f"{module}.streamable_http_client", streamable_http_client),
            patch(f"{module}.sse_client", sse_client),
        ):
            streamable, sse = (
                McpClient(McpServerInfo(name="s", transport=transport, url="http://s.invalid", api_key="k"))
                for transport in ("StreamableHTTP", "SSE")
            )
            anyio.run(open_streamable, streamable)
            sse._server()

        assert sent == {"StreamableHTTP": "Bearer k", "SSE": "Bearer k"}


class TestMcpClient:
    """Tests for McpClient class"""

    def test_initialization(self):
        server = McpServerInfo(name="test", command="echo")
        client = McpClient(
            server_config=server,
            connection_timeout=30,
            initialization_timeout=60,
        )
        assert client.server_config == server
        assert client.connection_timeout == 30
        assert client.initialization_timeout == 60

    def test_list_tools_not_initialized(self):
        server = McpServerInfo(name="test", command="echo")
        client = McpClient(server_config=server)
        with pytest.raises(McpProtocolError) as exc_info:
            client.list_tools()
        assert "not initialized" in str(exc_info.value).lower()

    def test_list_resources_not_initialized(self):
        server = McpServerInfo(name="test", command="echo")
        client = McpClient(server_config=server)
        with pytest.raises(McpProtocolError) as exc_info:
            client.list_resources()
        assert "not initialized" in str(exc_info.value).lower()

    def test_list_prompts_not_initialized(self):
        server = McpServerInfo(name="test", command="echo")
        client = McpClient(server_config=server)
        with pytest.raises(McpProtocolError) as exc_info:
            client.list_prompts()
        assert "not initialized" in str(exc_info.value).lower()


class TestParseClaudeDesktopConfig:
    """Tests for parse_claude_desktop_config function"""

    def test_parse_valid_config(self):
        config = {
            "mcpServers": {
                "filesystem": {
                    "command": "npx",
                    "args": ["-y", "@modelcontextprotocol/server-filesystem", "/tmp"],
                    "env": {"DEBUG": "true"},
                },
                "github": {
                    "command": "uvx",
                    "args": ["mcp-server-github"],
                },
            }
        }
        with tempfile.NamedTemporaryFile(mode="w", suffix=".json", delete=False) as f:
            json.dump(config, f)
            f.flush()

            servers = parse_claude_desktop_config(f.name)

        assert len(servers) == 2

        fs_server = next(s for s in servers if s.name == "filesystem")
        assert fs_server.command == "npx"
        assert fs_server.args == [
            "-y",
            "@modelcontextprotocol/server-filesystem",
            "/tmp",
        ]
        assert fs_server.env == {"DEBUG": "true"}
        assert fs_server.transport == "Stdio"

        gh_server = next(s for s in servers if s.name == "github")
        assert gh_server.command == "uvx"
        assert gh_server.args == ["mcp-server-github"]

    def test_parse_empty_config(self):
        config = {"mcpServers": {}}
        with tempfile.NamedTemporaryFile(mode="w", suffix=".json", delete=False) as f:
            json.dump(config, f)
            f.flush()
            servers = parse_claude_desktop_config(f.name)

        assert servers == []

    def test_parse_http_server(self):
        servers = parse_claude_desktop_config(
            "unused",
            {"mcpServers": {"remote": {"type": "http", "url": "https://example.com/mcp"}}},
        )

        assert servers[0].transport == "StreamableHTTP"
        assert servers[0].url == "https://example.com/mcp"

    def test_parse_nonexistent_file(self):
        servers = parse_claude_desktop_config("/nonexistent/path/config.json")
        assert servers == []

    def test_parse_invalid_json(self):
        with tempfile.NamedTemporaryFile(mode="w", suffix=".json", delete=False) as f:
            f.write("not valid json {")
            f.flush()
            servers = parse_claude_desktop_config(f.name)

        assert servers == []


class TestParseVscodeConfig:
    """Tests for parse_vscode_config function"""

    def test_parse_valid_config(self):
        config = {
            "mcp.servers": {
                "postgres": {
                    "command": "npx",
                    "args": ["-y", "@modelcontextprotocol/server-postgres"],
                    "transport": "SSE",
                    "url": "http://localhost:3000",
                }
            }
        }
        with tempfile.NamedTemporaryFile(mode="w", suffix=".json", delete=False) as f:
            json.dump(config, f)
            f.flush()
            servers = parse_vscode_config(f.name)

        assert len(servers) == 1
        assert servers[0].name == "postgres"
        assert servers[0].transport == "SSE"
        assert servers[0].url == "http://localhost:3000"

    def test_parse_nonexistent_file(self):
        servers = parse_vscode_config("/nonexistent/settings.json")
        assert servers == []

    def test_parse_http_type(self):
        servers = parse_vscode_config(
            "unused",
            {"mcp.servers": {"remote": {"type": "http", "url": "https://example.com/mcp"}}},
        )

        assert servers[0].transport == "StreamableHTTP"
        assert servers[0].url == "https://example.com/mcp"


class TestDiscoverServersFromConfigFiles:
    """Tests for discover_servers_from_config_files function"""

    def test_discover_from_multiple_files(self):
        config1 = {
            "mcpServers": {
                "server1": {"command": "cmd1"},
            }
        }
        config2 = {
            "mcpServers": {
                "server2": {"command": "cmd2"},
            }
        }

        with tempfile.NamedTemporaryFile(mode="w", suffix=".json", delete=False) as f1:
            json.dump(config1, f1)
            f1.flush()
            path1 = f1.name

        with tempfile.NamedTemporaryFile(mode="w", suffix=".json", delete=False) as f2:
            json.dump(config2, f2)
            f2.flush()
            path2 = f2.name

        servers = discover_servers_from_config_files([path1, path2])

        assert len(servers) == 2
        names = {s.name for s in servers}
        assert "server1" in names
        assert "server2" in names

    def test_discover_deduplicates_by_name(self):
        config1 = {"mcpServers": {"duplicate": {"command": "cmd1"}}}
        config2 = {"mcpServers": {"duplicate": {"command": "cmd2"}}}

        with tempfile.NamedTemporaryFile(mode="w", suffix=".json", delete=False) as f1:
            json.dump(config1, f1)
            f1.flush()
            path1 = f1.name

        with tempfile.NamedTemporaryFile(mode="w", suffix=".json", delete=False) as f2:
            json.dump(config2, f2)
            f2.flush()
            path2 = f2.name

        servers = discover_servers_from_config_files([path1, path2])

        assert len(servers) == 1
        assert servers[0].name == "duplicate"
        assert servers[0].command == "cmd1"

    def test_discover_with_nonexistent_files(self):
        servers = discover_servers_from_config_files(["/nonexistent1.json", "/nonexistent2.json"])
        assert servers == []

    def test_discover_empty_list(self):
        servers = discover_servers_from_config_files([])
        assert servers == []
