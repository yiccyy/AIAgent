#!/usr/bin/env python3
"""探测明确指定环境的健康、知识库元数据和 MCP 发现；不提交 Agent 任务或调用模型。"""

import argparse
from datetime import datetime, timezone
import json
from pathlib import Path
import urllib.error
import urllib.parse
import urllib.request

from verify_mcp_ready import rpc


def base_url(value):
    """限制基础地址格式，避免凭据或查询串进入验收记录。"""
    parsed = urllib.parse.urlsplit(value)
    if parsed.scheme not in ("http", "https") or not parsed.netloc or parsed.username or parsed.password \
            or parsed.query or parsed.fragment:
        raise argparse.ArgumentTypeError("需要不含凭据、查询参数和片段的 HTTP 基础地址")
    return value.rstrip("/")


def check(args):
    """每个探针只执行一次；失败保留缺项，不能把软件契约验证当作运行环境已经就绪。"""
    if args.output.exists():
        raise ValueError("验收记录已存在，拒绝覆盖")
    headers = json.loads(args.headers_file.read_text()) if args.headers_file else {}
    report = {"checked_at": datetime.now(timezone.utc).isoformat(), "all_ready": False,
              "task_submitted": False, "real_model_calls": 0, "load_test_started": False, "checks": []}

    def probe(name, operation):
        """只保存检查结果和必要计数，不记录身份头、原始文档或远端异常正文。"""
        item = {"name": name, "ok": False}
        try:
            item.update(operation())
            item["ok"] = True
        except Exception as error:
            item["error_type"] = type(error).__name__
            if isinstance(error, urllib.error.HTTPError):
                item["http_status"] = error.code
        report["checks"].append(item)
        return item["ok"]

    def get_json(url):
        """有截止时间的元数据请求，身份只从显式文件读入并留在内存。"""
        request = urllib.request.Request(url, headers=headers)
        with urllib.request.urlopen(request, timeout=args.timeout) as response:
            content = response.read(2 * 1024 * 1024 + 1)
            if len(content) > 2 * 1024 * 1024:
                raise ValueError("元数据响应超限")
            return json.loads(content)

    def health(url):
        """仅 UP 视为健康，HTTP 可连接但依赖 DOWN 时不通过。"""
        state = get_json(url + "/actuator/health").get("status")
        if state != "UP":
            raise ValueError("服务依赖未就绪")
        return {"status": state}

    for name in ("agent", "mcp", "rag"):
        url = getattr(args, name + "_url")
        probe(name + "_health", lambda url=url: health(url))

    def knowledge():
        """核对知识库是否存在及其报告的文档数，正文与向量版本仍需单独验收。"""
        bases = get_json(args.rag_url + "/internal/v1/rag/knowledge-bases")
        found = next(item for item in bases if item["knowledgeBaseId"] == "service-description")
        if found["documentCount"] < args.expected_documents:
            raise ValueError("知识库文档不足")
        return {"reported_documents": found["documentCount"], "content_version_verified": False}

    def tools():
        """通过真实 HTTP 完成 MCP 握手与发现，不执行业务工具。"""
        url = args.mcp_url + "/api/mcp"
        initialized = rpc(url, "initialize", {"protocolVersion": "2025-06-18", "capabilities": {},
                          "clientInfo": {"name": "readiness-probe", "version": "1"}}, 1, headers, args.timeout)
        rpc(url, "notifications/initialized", {}, None, headers, args.timeout)
        definitions = rpc(url, "tools/list", {}, 2, headers, args.timeout)["tools"]
        names = {item["name"] for item in definitions}
        required = {"query_log", "query_trace_id_by_condition", "query_log_list_by_tracelog",
                    "query_service_release_history", "search_code", "read_code_file", "findServiceEntry",
                    "rag.search_knowledge"}
        if not required.issubset(names):
            raise ValueError("必需工具未发布")
        return {"tool_count": len(names), "protocol_version": initialized["protocolVersion"]}

    healthy = {item["name"]: item["ok"] for item in report["checks"]}
    if healthy["rag_health"]:
        probe("knowledge_metadata", knowledge)
    if healthy["mcp_health"]:
        probe("mcp_http_discovery", tools)
    report["infrastructure_preflight_passed"] = all(item["ok"] for item in report["checks"])
    report["remaining"] = ["运行中代码与配置版本绑定", "知识库正文及向量版本核对", "真实模型和 Agent 任务闭环"]
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(report, ensure_ascii=False))
    return 0 if report["infrastructure_preflight_passed"] else 1


def main():
    """目标地址必须显式提供，不猜测环境、不启动或停止服务。"""
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("agent", "mcp", "rag"):
        parser.add_argument("--" + name + "-url", required=True, type=base_url)
    parser.add_argument("--headers-file", type=Path)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--expected-documents", type=int, default=48)
    parser.add_argument("--timeout", type=float, default=3)
    args = parser.parse_args()
    if not 0 < args.timeout <= 30 or args.expected_documents < 1:
        parser.error("超时必须在 0 到 30 秒之间，文档数量必须为正数")
    raise SystemExit(check(args))


if __name__ == "__main__":
    main()
