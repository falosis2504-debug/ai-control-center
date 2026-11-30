"""`acc mcp` - MCP stdio server exposing the control plane's provider-neutral tools.

Tool definitions are fetched from GET /api/v1/tools, so MCP and REST never drift. agentId/sessionId are filled in
automatically when the caller omits them: from ACC_* env (set by `acc run`) or from the hook state of the parent
agent process (the MCP server is spawned by the agent, e.g. Claude Code, whose pid the SessionStart hook recorded).
"""
import json
import os
import sys

from . import config, envinfo, state
from .client import Client, ApiError


def session_defaults():
    d = {}
    if os.environ.get("ACC_SESSION_ID"):
        d = {"sessionId": os.environ["ACC_SESSION_ID"], "agentId": os.environ.get("ACC_AGENT_ID"),
             "projectId": os.environ.get("ACC_PROJECT_ID")}
    else:
        for pid in filter(None, [os.getppid(), envinfo.find_ancestor(["claude", "codex", "gemini", "node"])]):
            s = state.by_pid(pid)
            if s:
                d = {"sessionId": s.get("sessionId"), "agentId": s.get("agentId"), "projectId": s.get("projectId")}
                break
    return {k: v for k, v in d.items() if v and v != "None"}


def fill(args, schema, defaults):
    props = (schema or {}).get("properties", {})
    out = dict(args or {})
    for k, v in defaults.items():
        if k in props and not out.get(k):
            if k == "projectId" and (out.get("projectKey") or out.get("taskId") or out.get("cwd")):
                continue
            out[k] = v
    return out


def _types():
    try:
        import mcp_types as types          # mcp >= 2
    except ImportError:
        import mcp.types as types          # mcp 1.x
    return types


def main():
    try:
        from mcp.server.lowlevel import Server
        from mcp.server.stdio import stdio_server
        import anyio
        types = _types()
    except ImportError:
        print("acc mcp requires the 'mcp' package: pip install 'acc-agent[mcp]'", file=sys.stderr)
        return 1

    client = Client(config.load(), timeout=15)
    try:
        defs = client.get("/api/v1/tools")
    except Exception as e:
        print("acc mcp: cannot load tools from control plane: %s" % e, file=sys.stderr)
        return 1
    by_name = {d["name"]: d for d in defs}
    tool_list = [types.Tool(name=d["name"], description=d["description"], inputSchema=d["inputSchema"]) for d in defs]

    async def invoke(name, arguments):
        d = by_name.get(name)
        if not d:
            return [types.TextContent(type="text", text=json.dumps({"error": {"code": "UNKNOWN_TOOL", "message": name}}))]
        args = fill(arguments, d["inputSchema"], session_defaults())
        try:
            res = await anyio.to_thread.run_sync(lambda: client.tool(name, args, retries=1))
            return [types.TextContent(type="text", text=json.dumps(res, ensure_ascii=False, default=str))]
        except ApiError as e:
            return [types.TextContent(type="text", text=json.dumps({"error": {"code": e.code, "message": e.message, "details": e.details}}, default=str))]
        except ConnectionError as e:
            return [types.TextContent(type="text", text=json.dumps({"error": {"code": "UNREACHABLE", "message": str(e)}}))]

    try:   # mcp >= 2: constructor-registered handlers
        async def on_list_tools(ctx, params):
            return types.ListToolsResult(tools=tool_list)

        async def on_call_tool(ctx, params):
            return types.CallToolResult(content=await invoke(params.name, params.arguments or {}))

        server = Server("acc", on_list_tools=on_list_tools, on_call_tool=on_call_tool)
    except TypeError:   # mcp 1.x: decorators
        server = Server("acc")

        @server.list_tools()
        async def list_tools():
            return tool_list

        @server.call_tool()
        async def call_tool(name, arguments):
            return await invoke(name, arguments)

    async def run():
        async with stdio_server() as (r, w):
            await server.run(r, w, server.create_initialization_options())

    anyio.run(run)
    return 0
