"""Spawns `acc mcp` over stdio with the official MCP client, lists tools and calls two of them."""
import asyncio, json, sys
from mcp import ClientSession, StdioServerParameters
from mcp.client.stdio import stdio_client

async def main(acc, project):
    params = StdioServerParameters(command=acc, args=["mcp"])
    async with stdio_client(params) as (r, w):
        async with ClientSession(r, w) as s:
            await s.initialize()
            tools = (await s.list_tools()).tools
            print("tools:", len(tools), sorted(t.name for t in tools)[:6], "...")
            res = await s.call_tool("list_remaining_tasks", {"projectKey": project})
            rows = json.loads(res.content[0].text)
            print("remaining via MCP:", [t["key"] for t in rows])
            res = await s.call_tool("claim_task", {"taskId": "NOPE-1", "agentId": "x"})
            print("error passthrough:", json.loads(res.content[0].text)["error"]["code"])

asyncio.run(main(sys.argv[1], sys.argv[2]))
