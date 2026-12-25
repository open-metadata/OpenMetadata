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
MCP (Model Context Protocol) Client

This module provides a client for communicating with MCP servers over HTTP
transports (SSE, Streamable HTTP), built on the official MCP Python SDK.

The Stdio transport (spawning a local subprocess) is not supported; MCP servers
are reached over HTTP by URL instead.
"""

import json
from collections.abc import AsyncIterator
from contextlib import ExitStack, asynccontextmanager
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

import httpx2
from anyio.from_thread import BlockingPortal, start_blocking_portal
from pydantic import BaseModel, ConfigDict

from mcp import Client, ClientSession
from mcp.client.sse import sse_client
from mcp.client.streamable_http import streamable_http_client
from mcp.types import (
    Implementation,
    ListPromptsRequest,
    ListResourcesRequest,
    ListToolsRequest,
    PaginatedRequestParams,
)
from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()

# A server that keeps sending a next cursor stops being read after this many pages.
# ADR:2026-11-28-the-mcp-connector-reads-at-most-20-pages-per-listing
MAX_LIST_PAGES = 20

_LIST_REQUESTS = {"tools": ListToolsRequest, "resources": ListResourcesRequest, "prompts": ListPromptsRequest}


class _RawResult(BaseModel):
    """A result as the server sent it: with no declared fields, every key is kept as an extra."""

    model_config = ConfigDict(extra="allow")


# Client info sent during initialization
CLIENT_INFO = {
    "name": "openmetadata-ingestion",
    "version": "1.0.0",
}

# Guidance surfaced when a server is configured with the unsupported Stdio transport.
STDIO_TRANSPORT_REMOVED_MSG = (
    "Stdio transport is no longer supported. "
    "Run the MCP server over HTTP (StreamableHTTP or SSE) and set its 'url'. "
    "To wrap a stdio server, use a stdio-to-HTTP proxy such as mcp-proxy."
)


@dataclass
class McpServerInfo:
    """Information about an MCP server discovered from config or connection"""

    name: str
    transport: str = "Stdio"
    command: str | None = None
    args: list[str] | None = None
    env: dict[str, str] | None = None
    url: str | None = None
    api_key: str | None = None
    server_info: dict[str, Any] | None = None
    capabilities: dict[str, Any] | None = None
    tools: list[dict[str, Any]] = field(default_factory=list)
    resources: list[dict[str, Any]] = field(default_factory=list)
    prompts: list[dict[str, Any]] = field(default_factory=list)
    # What the server answered for. An empty list it returned differs from one it failed to return.
    listed: set[str] = field(default_factory=set)


class McpProtocolError(Exception):
    """Exception raised for MCP protocol errors"""


_CLIENT_NOT_INITIALIZED = "Client not initialized"


class McpClient:
    """
    Client for communicating with MCP servers over HTTP, on the official MCP Python SDK.

    Supported transport types:
    - SSE: the HTTP+SSE transport
    - StreamableHTTP: the Streamable HTTP transport

    Stdio transport is not supported (see STDIO_TRANSPORT_REMOVED_MSG).

    The SDK is async and this connector is not, so the SDK session runs on a blocking portal
    (an event loop on a worker thread) from initialize() until close().
    """

    def __init__(
        self,
        server_config: McpServerInfo,
        connection_timeout: int = 30,
        initialization_timeout: int = 60,
    ):
        self.server_config = server_config
        self.connection_timeout = connection_timeout
        self.initialization_timeout = initialization_timeout
        self._connected = False
        self._exit_stack: ExitStack | None = None
        self._portal: BlockingPortal | None = None
        self._client: Client | None = None

    def connect(self) -> None:
        """Validate the server's transport and URL; the connection opens in initialize()."""
        transport_type = self.server_config.transport.lower()

        if transport_type == "stdio":
            raise McpProtocolError(STDIO_TRANSPORT_REMOVED_MSG)
        if transport_type not in ("sse", "streamablehttp"):
            raise McpProtocolError(f"Unsupported transport type: {transport_type}")
        if not self.server_config.url:
            raise McpProtocolError(f"URL required for {transport_type} transport")
        self._connected = True

    def initialize(self) -> dict[str, Any]:
        """
        Open the MCP session: the SDK negotiates the protocol version with the server.

        Returns server information and capabilities.
        """
        if not self._connected:
            raise McpProtocolError("Not connected")

        self._exit_stack = ExitStack()
        try:
            self._portal = self._exit_stack.enter_context(start_blocking_portal())
            # The SDK performs the initialize/discover handshake inside Client.__aenter__ using
            # the session's read_timeout_seconds, so the handshake is bounded by the user's
            # initialization_timeout. Subsequent list requests override this per-call (see _list).
            client = Client(
                self._server(),
                read_timeout_seconds=self.initialization_timeout,
                client_info=Implementation(name=CLIENT_INFO["name"], version=CLIENT_INFO["version"]),
            )
            self._client = self._exit_stack.enter_context(self._portal.wrap_async_context_manager(client))
        except Exception as exc:
            self.close()
            raise McpProtocolError(f"Failed to initialize MCP session: {_reason(exc)}") from exc

        info = self._client.server_info
        self.server_config.server_info = {
            **(info.model_dump(exclude_none=True) if info else {}),
            "protocolVersion": self._client.protocol_version,
        }
        self.server_config.capabilities = self._client.server_capabilities.model_dump(by_alias=True, exclude_none=True)
        return {
            "protocolVersion": self._client.protocol_version,
            "serverInfo": self.server_config.server_info,
            "capabilities": self.server_config.capabilities,
        }

    def _server(self) -> Any:
        """What the SDK client connects to: the HTTP transport for this server's URL."""
        url = self.server_config.url
        if not url:
            raise McpProtocolError(f"URL required for {self.server_config.transport} transport")
        headers = {"Authorization": f"Bearer {self.server_config.api_key}"} if self.server_config.api_key else {}
        if self.server_config.transport.lower() == "sse":
            # The SDK waits sse_read_timeout (300s, reset by keepalives) for the endpoint event.
            return sse_client(
                url,
                headers=headers,
                timeout=self.connection_timeout,
                sse_read_timeout=self.connection_timeout,
            )
        return _streamable_http(url, headers, self.connection_timeout)

    def list_tools(self) -> list[dict[str, Any]]:
        """List all tools available on the MCP server"""
        tools = self._list("tools")
        self.server_config.tools = tools
        self.server_config.listed.add("tools")
        return tools

    def list_resources(self) -> list[dict[str, Any]]:
        """List all resources available on the MCP server"""
        resources = self._list("resources")
        self.server_config.resources = resources
        self.server_config.listed.add("resources")
        return resources

    def list_prompts(self) -> list[dict[str, Any]]:
        """List all prompts available on the MCP server"""
        prompts = self._list("prompts")
        self.server_config.prompts = prompts
        self.server_config.listed.add("prompts")
        return prompts

    def _list(self, kind: str) -> list[dict[str, Any]]:
        """
        Every page of one listing, as the server sent it.

        Raw dicts keep the protocol's camelCase keys the converters read. The SDK still checks each
        page against its models, so one item that breaks the schema fails the listing.
        Stops after MAX_LIST_PAGES or on a repeated cursor, so a server that keeps answering with a
        next cursor cannot hold the ingestion.
        """
        if not self._client or not self._portal:
            raise McpProtocolError(_CLIENT_NOT_INITIALIZED)
        if (self.server_config.capabilities or {}).get(kind) is None:
            return []

        items: list[dict[str, Any]] = []
        cursor: str | None = None
        seen: set[str] = set()
        try:
            for _ in range(MAX_LIST_PAGES):
                request = _LIST_REQUESTS[kind](params=PaginatedRequestParams(cursor=cursor))
                page = self._portal.call(_raw_request, self._client.session, request, self.connection_timeout)
                items.extend(page.get(kind) or [])
                cursor = page.get("nextCursor")
                if not cursor or cursor in seen:
                    break
                seen.add(cursor)
            else:
                logger.warning(
                    "Stopped reading %s from '%s' after %d pages", kind, self.server_config.name, MAX_LIST_PAGES
                )
        except Exception as exc:
            raise McpProtocolError(f"Failed to list {kind}: {_reason(exc)}") from exc
        return items

    def close(self) -> None:
        """Close the MCP connection"""
        if self._exit_stack:
            try:
                self._exit_stack.close()
            except Exception as exc:
                logger.debug("Error closing MCP session: %s", exc)
        self._exit_stack = None
        self._portal = None
        self._client = None
        self._connected = False


@asynccontextmanager
async def _streamable_http(url: str, headers: dict[str, str], timeout: int) -> AsyncIterator[Any]:
    """The Streamable HTTP transport on an HTTP client that carries the server's credential."""
    async with (
        # A long read limit like the SDK's own client: a server may hold a reply stream open.
        httpx2.AsyncClient(headers=headers, timeout=httpx2.Timeout(timeout, read=300)) as http_client,
        streamable_http_client(url, http_client=http_client) as streams,
    ):
        yield streams


async def _raw_request(
    session: ClientSession, request: Any, read_timeout_seconds: float | None = None
) -> dict[str, Any]:
    """One request through the SDK session, its result as the server's raw dict.

    read_timeout_seconds overrides the session-level timeout for this single request
    (connection_timeout for list calls), keeping the handshake's initialization_timeout
    isolated to the initialize/discover phase.
    """
    result = await session.send_request(request, _RawResult, request_read_timeout_seconds=read_timeout_seconds)
    return result.model_extra or {}


def _reason(exc: BaseException) -> str:
    """The first concrete error: the SDK runs on anyio, which wraps failures in exception groups."""
    while inner := getattr(exc, "exceptions", None):
        exc = inner[0]
    return str(exc) or type(exc).__name__


def parse_claude_desktop_config(config_path: str, config: dict | None = None) -> list[McpServerInfo]:
    """
    Parse Claude Desktop configuration file to extract MCP server definitions.

    The config file format (claude_desktop_config.json):
    {
        "mcpServers": {
            "server_name": {
                "command": "npx",
                "args": ["-y", "@modelcontextprotocol/server-filesystem", "/path"],
                "env": {"KEY": "value"}
            }
        }
    }
    """
    if config is None:
        path = Path(config_path).expanduser()
        if not path.exists():
            logger.warning(f"Config file not found: {config_path}")
            return []

        try:
            with open(path, "r", encoding="utf-8") as f:  # noqa: PTH123
                config = json.load(f)
        except json.JSONDecodeError as e:
            logger.error(f"Failed to parse config file {config_path}: {e}")
            return []

    servers = []
    mcp_servers = config.get("mcpServers", {})

    for name, server_config in mcp_servers.items():
        transport = _get_transport(server_config)
        server_info = McpServerInfo(
            name=name,
            transport=transport,
            command=server_config.get("command"),
            args=server_config.get("args", []),
            env=server_config.get("env", {}),
            url=server_config.get("url"),
        )
        servers.append(server_info)
        logger.debug(f"Found MCP server '{name}' in config")

    return servers


def parse_vscode_config(config_path: str, config: dict | None = None) -> list[McpServerInfo]:
    """
    Parse VS Code settings.json to extract MCP server definitions.

    VS Code MCP format:
    {
        "mcp.servers": {
            "server_name": {
                "command": "...",
                "args": [...],
                "env": {...}
            }
        }
    }
    """
    if config is None:
        path = Path(config_path).expanduser()
        if not path.exists():
            logger.warning(f"VS Code settings not found: {config_path}")
            return []

        try:
            with open(path, "r", encoding="utf-8") as f:  # noqa: PTH123
                config = json.load(f)
        except json.JSONDecodeError as e:
            logger.error(f"Failed to parse VS Code settings {config_path}: {e}")
            return []

    servers = []
    mcp_servers = config.get("mcp.servers", {})

    for name, server_config in mcp_servers.items():
        server_info = McpServerInfo(
            name=name,
            transport=_get_transport(server_config),
            command=server_config.get("command"),
            args=server_config.get("args", []),
            env=server_config.get("env", {}),
            url=server_config.get("url"),
        )
        servers.append(server_info)
        logger.debug(f"Found MCP server '{name}' in VS Code config")

    return servers


def _get_transport(server_config: dict[str, Any]) -> str:
    """Map client configuration transport names to OpenMetadata's schema values."""
    transport = server_config.get("transport") or server_config.get("type") or "Stdio"
    normalized = transport.lower()
    return {"http": "StreamableHTTP", "sse": "SSE", "streamablehttp": "StreamableHTTP"}.get(normalized, transport)


def discover_servers_from_config_files(
    config_paths: list[str],
) -> list[McpServerInfo]:
    """
    Discover MCP servers from a list of configuration file paths.

    Automatically detects config file format based on content.
    """
    all_servers = []
    seen_names = set()

    for config_path in config_paths:
        path = Path(config_path).expanduser()
        if not path.exists():
            logger.warning(f"Config file not found: {config_path}")
            continue

        try:
            with open(path, "r", encoding="utf-8") as f:  # noqa: PTH123
                config = json.load(f)

            if "mcpServers" in config:
                servers = parse_claude_desktop_config(config_path, config)
            elif "mcp.servers" in config:
                servers = parse_vscode_config(config_path, config)
            else:
                logger.warning(f"Unknown config format in {config_path}")
                continue

            for server in servers:
                if server.name not in seen_names:
                    all_servers.append(server)
                    seen_names.add(server.name)

        except Exception as e:
            logger.warning(f"Error processing config {config_path}: {e}")

    return all_servers
