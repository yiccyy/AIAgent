#!/usr/bin/env python3
"""启动独占的临时 Java MCP，串行验证真实 HTTP 工具闭环后关闭；不调用模型、不施压。"""

import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import time
import urllib.request
import uuid


ROOT = Path(__file__).resolve().parents[1]


def canonical(value):
    """递归排序 Schema，保持与 MCP 服务的工具定义哈希算法一致。"""
    if isinstance(value, dict):
        return {key: canonical(value[key]) for key in sorted(value)}
    if isinstance(value, list):
        return [canonical(item) for item in value]
    return value


def schema_hash(tool):
    """计算客户端实际发现的工具定义版本，不绕过服务端 Schema 校验。"""
    data = {"description": tool.get("description", ""), "inputSchema": canonical(tool["inputSchema"]),
            "name": tool["name"], "resultProtocolVersion": "1"}
    raw = json.dumps(data, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    return hashlib.sha256(raw).hexdigest()


def rpc(url, method, params, identifier, headers=None, timeout=20):
    """发起一次有截止时间的 MCP HTTP 请求，兼容 JSON 与 SSE 的最终 JSON-RPC 响应。"""
    body = {"jsonrpc": "2.0", "method": method, "params": params}
    if identifier is not None:
        body["id"] = identifier
    request_headers = {"Content-Type": "application/json", "Accept": "application/json, text/event-stream",
                       "MCP-Protocol-Version": "2025-06-18", **(headers or {})}
    request = urllib.request.Request(url, json.dumps(body, ensure_ascii=False).encode("utf-8"), request_headers)
    with urllib.request.urlopen(request, timeout=timeout) as response:
        text = response.read(2 * 1024 * 1024).decode("utf-8")
        if identifier is None:
            return None
        if text.lstrip().startswith("{"):
            result = json.loads(text)
        else:
            messages = [json.loads(line[5:].strip()) for line in text.splitlines() if line.startswith("data:")]
            result = next(item for item in messages if item.get("id") == identifier)
    if "error" in result:
        raise RuntimeError("MCP JSON-RPC 失败: " + json.dumps(result["error"], ensure_ascii=False))
    return result["result"]


def verify(classpath, database, output):
    """1、启动独立进程；2、发现工具；3、调用索引日志及代码工具；4、保存结果并关闭自有进程。"""
    if output.exists():
        raise ValueError("验证输出目录已存在，拒绝覆盖")
    if not Path(str(database) + ".mv.db").is_file():
        raise ValueError("已准备的日志索引库不存在")
    output.mkdir(parents=True)
    log = output / "server.log"
    command = ["java", "-Xmx1g", "-Dfile.encoding=UTF-8", "-cp", classpath.read_text().strip(),
               "com.aiagent.mcp.McpServerApplication", "--server.address=127.0.0.1", "--server.port=0",
               "--spring.datasource.url=jdbc:h2:mem:preparation_tools;MODE=MySQL;DB_CLOSE_DELAY=-1",
               "--spring.datasource.driver-class-name=org.h2.Driver", "--spring.datasource.username=sa",
               "--spring.datasource.password=", "--app.sandbox-client.auth-token=preparation-only-token",
               "--app.mock-log.enabled=true", "--app.mock-log.database-path=" + str(database),
               "--app.devops-client.mock-enabled=true", "--app.code-read.mock-enabled=true"]
    report = {"verification": "FAIL", "load_test_started": False, "real_model_calls": 0, "checks": []}
    with log.open("w", encoding="utf-8") as stream:
        process = subprocess.Popen(command, cwd=ROOT, stdout=stream, stderr=subprocess.STDOUT)
        try:
            deadline = time.monotonic() + 45
            port = None
            while time.monotonic() < deadline and process.poll() is None:
                match = re.search(r"Tomcat started on port (\d+)", log.read_text(encoding="utf-8"))
                if match:
                    port = int(match.group(1))
                    break
                time.sleep(0.25)
            if port is None:
                raise RuntimeError("独立 MCP 没有启动成功，检查本批 server.log")
            url = "http://127.0.0.1:%d/api/mcp" % port
            initialized = rpc(url, "initialize", {"protocolVersion": "2025-06-18", "capabilities": {},
                              "clientInfo": {"name": "preparation-check", "version": "1"}}, 1)
            report["protocol_version"] = initialized["protocolVersion"]
            rpc(url, "notifications/initialized", {}, None)
            tools = {tool["name"]: tool for tool in rpc(url, "tools/list", {}, 2)["tools"]}
            report["discovered_tools"] = len(tools)
            identifier = 2

            def call(name, arguments):
                """串行执行一个真实工具请求，断言协议层和业务信封均成功。"""
                nonlocal identifier
                identifier += 1
                result = rpc(url, "tools/call", {"name": name, "arguments": arguments,
                             "_meta": {"expectedSchemaHash": schema_hash(tools[name]),
                                       "idempotencyKey": uuid.uuid4().hex + uuid.uuid4().hex,
                                       "tenantId": "preparation-tenant", "userId": "preparation-user"}}, identifier)
                envelope = result.get("structuredContent")
                if envelope is None:
                    envelope = json.loads(next(item["text"] for item in result["content"] if item["type"] == "text"))
                if result.get("isError") or envelope.get("status") != "SUCCESS":
                    raise RuntimeError(name + " 调用失败: " + json.dumps(envelope, ensure_ascii=False))
                report["checks"].append(name)
                return envelope["result"]

            app = "open.bangumi.view-gateway"
            trace = "839dd2f5-3882-42e4-41cb-911ba7e7bfcd"
            background = call("query_log", {"query": "log.msg ~ 'request completed'", "app_id": app,
                              "env": "uat", "from_time": "now-1h", "to_time": "now", "page_size": 20})
            if background["data"]["total"] < 1000 or len(background["data"]["logs"]) != 20:
                raise RuntimeError("真实 MCP 没有访问高密度背景数据或分页未生效")
            report["background_matches"] = background["data"]["total"]
            traces = call("query_trace_id_by_condition", {"query": "trace_id = '" + trace + "'", "app_id": app,
                          "env": "uat", "from_time": "now-15m", "to_time": "now"})
            if trace not in json.dumps(traces):
                raise RuntimeError("Trace 去重查询没有返回当前场景")
            call("query_app_list_by_tracelog", {"trace_id": trace})
            logs = call("query_log_list_by_tracelog", {"trace_id": trace})
            if "episodes=0" not in json.dumps(logs) or "baseline view assembler failed" not in json.dumps(logs):
                raise RuntimeError("代码排障日志证据缺失")
            releases = call("query_service_release_history", {"app_id": app, "env": "uat",
                            "from_time": "now-15m", "to_time": "now"})
            release = next(item for item in releases["data"]["deployments"] if item["version"] == "2026.07.14-rc3")
            commit = release["commitId"]
            search = call("search_code", {"app_id": app, "commit_id": commit, "query": "firstEpisode.getEpisodeId"})
            content = call("read_code_file", {"app_id": app, "commit_id": commit,
                           "file_path": search["matches"][0]["filePath"], "start_line": 1, "end_line": 21})
            if "firstEpisode.getEpisodeId" not in content["content"]:
                raise RuntimeError("运行版本到代码片段的闭环校验失败")
            report.update({"verification": "PASS", "mcp_http_verified": True, "commit_id": commit,
                           "database": str(database), "temporary_server_port": port})
        except Exception as error:
            report["error"] = str(error)
            raise
        finally:
            process.terminate()
            try:
                process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait(timeout=5)
            report["temporary_server_stopped"] = process.poll() is not None
            (output / "verification.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(report, ensure_ascii=False))


def main():
    """只接受显式的已编译主类路径、新输出目录和独立索引库。"""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--classpath", type=Path, required=True)
    parser.add_argument("--database", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    verify(args.classpath.resolve(), args.database.resolve(), args.output.resolve())


if __name__ == "__main__":
    main()
