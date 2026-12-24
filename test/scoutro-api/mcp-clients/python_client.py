"""Official Python SDK (package mcp, 2.x) over HTTP. Usage: python_client.py URL; token in SCOUTRO_TOKEN. GPL-2.0-or-later."""
import asyncio
import json
import os
import sys

import httpx2
from mcp import Client
from mcp.client.streamable_http import streamable_http_client


async def session(mode):
    async with httpx2.AsyncClient(headers={"Authorization": "Bearer " + os.environ["SCOUTRO_TOKEN"]}, trust_env=False, timeout=30) as http:
        async with Client(streamable_http_client(sys.argv[1], http_client=http), mode=mode) as client:
            tools = await client.list_tools()
            result = await client.call_tool("scoutro_search", {"q": "Java", "collection": "mcpa"})
            wrong = await client.call_tool("scoutro_search", {"q": "Java", "collection": "mcpb"})
            return {"protocol": client.protocol_version, "tools": [t.name for t in tools.tools], "text": result.content[0].text,
                    "isError": bool(result.is_error), "foreign": wrong.content[0].text, "foreignIsError": bool(wrong.is_error)}


for wanted in ("auto", "legacy"):
    print(json.dumps(asyncio.run(asyncio.wait_for(session(wanted), 60))))
