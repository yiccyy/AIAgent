from __future__ import annotations

"""调用当前项目的 rag-service，执行服务入口定位检索评测。"""

import argparse
import json
import os
import tempfile
import time
from datetime import datetime, timezone
from pathlib import Path
from typing import Any
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen


EVAL_DIR = Path(__file__).resolve().parent
DEFAULT_CASE_FILE = EVAL_DIR / "cases.json"
DEFAULT_ENDPOINT = "http://localhost:8201/internal/v1/rag/service-entry/search"
DEFAULT_HEALTH_URL = "http://localhost:8201/actuator/health"
# 默认报告放到临时目录，避免运行评测后把生成物重新写回仓库。
REPORT_ROOT = Path(tempfile.gettempdir()) / "aiagent-entry-eval"


def run_eval(case_file: Path, output_dir: Path, endpoint: str, health_url: str,
    timeout_seconds: float, recall_k: int) -> dict[str, Any]:
    """执行整批入口检索评测，并保留每条请求的原始响应和评分结果。"""

    _prepare_local_network_environment()
    cases = _load_cases(case_file)
    health = _check_health(health_url, timeout_seconds)
    if health["status"] != "healthy":
        report = _build_infrastructure_report(case_file, endpoint, health, cases, recall_k)
    else:
        results = []
        for index, case in enumerate(cases, 1):
            print(f"入口检索评测进度: {index}/{len(cases)} {case['case_id']}", flush=True)
            results.append(_run_case(case, endpoint, timeout_seconds, recall_k))
        report = _build_report(case_file, endpoint, health, results, recall_k)
    report["report_paths"] = _write_report(report, output_dir)
    return report


def _load_cases(case_file: Path) -> list[dict[str, Any]]:
    """读取当前评测集，Ground Truth 只在本地评分阶段使用。"""

    payload = json.loads(case_file.read_text(encoding="utf-8"))
    cases = payload.get("cases") if isinstance(payload, dict) else None
    if not isinstance(cases, list) or not cases:
        raise ValueError("cases.json 必须包含非空 cases 数组")
    return cases


def _prepare_local_network_environment() -> None:
    """让本地服务地址绕过代理，避免代理错误被误判为服务健康状态。"""

    for name in ("NO_PROXY", "no_proxy"):
        current_hosts = [item.strip() for item in os.environ.get(name, "").split(",") if item.strip()]
        for host in ("localhost", "127.0.0.1"):
            if host not in current_hosts:
                current_hosts.append(host)
        os.environ[name] = ",".join(current_hosts)


def _check_health(url: str, timeout_seconds: float) -> dict[str, Any]:
    """检查当前项目的 rag-service，避免把依赖未启动误报成能力失败。"""

    started_at = time.perf_counter()
    try:
        response = _request_json("GET", url, None, timeout_seconds)
        status = response["status_code"]
        payload = response["body"]
        healthy = status == 200 and (not isinstance(payload, dict) or payload.get("status") in (None, "UP"))
        return {
            "status": "healthy" if healthy else "unhealthy",
            "http_status": status,
            "body": payload,
            "latency_ms": _elapsed_millis(started_at),
        }
    except Exception as exception:
        return {
            "status": "unhealthy",
            "http_status": None,
            "body": None,
            "latency_ms": _elapsed_millis(started_at),
            "error": str(exception),
        }


def _run_case(case: dict[str, Any], endpoint: str, timeout_seconds: float,
    recall_k: int) -> dict[str, Any]:
    """把 Case 映射成当前 rag-service 请求，单条失败不影响其他 Case。"""

    started_at = time.perf_counter()
    request_body = {
        "problemDescription": str(case["user_input"]).strip(),
        "clues": list(case.get("clues") or []),
    }
    try:
        response = _request_json("POST", endpoint, request_body, timeout_seconds)
        if response["status_code"] < 200 or response["status_code"] >= 300:
            raise RuntimeError(f"HTTP {response['status_code']}：{json.dumps(response['body'], ensure_ascii=False)}")
        return _score_case(case, request_body, response["body"], _elapsed_millis(started_at), recall_k)
    except Exception as exception:
        return {
            "case_id": case["case_id"],
            "title": case["title"],
            "split": case["split"],
            "execution_status": "case_failed",
            "target_entry_service": case["target_entry_service"],
            "request": request_body,
            "returned_top1": None,
            "returned_candidates": [],
            "target_rank": None,
            "entry_service_hit_at_1": False,
            "entry_service_recall_at_k": False,
            "entry_service_mrr_at_k": 0.0,
            "latency_ms": _elapsed_millis(started_at),
            "raw_response": None,
            "error": str(exception),
        }


def _score_case(case: dict[str, Any], request_body: dict[str, Any], body: Any,
    latency_ms: int, recall_k: int) -> dict[str, Any]:
    """按当前响应的推荐入口和备用入口计算排名指标。"""

    if not isinstance(body, dict):
        raise ValueError("接口响应必须是 JSON 对象")
    recommended = body.get("recommendedService")
    fallback = body.get("fallbackServices") or []
    candidates = [item for item in [recommended, *fallback] if isinstance(item, dict)]
    normalized = [_normalize_candidate(item, index) for index, item in enumerate(candidates, 1)]
    target = str(case["target_entry_service"]).strip()
    target_rank = next((item["rank"] for item in normalized if item["app_id"] == target), None)
    return {
        "case_id": case["case_id"],
        "title": case["title"],
        "split": case["split"],
        "execution_status": "completed",
        "target_entry_service": target,
        "request": request_body,
        "returned_top1": normalized[0]["app_id"] if normalized else None,
        "returned_candidates": normalized,
        "target_rank": target_rank,
        "entry_service_hit_at_1": target_rank == 1,
        "entry_service_recall_at_k": target_rank is not None and target_rank <= recall_k,
        "entry_service_mrr_at_k": 1 / target_rank if target_rank is not None and target_rank <= recall_k else 0.0,
        "latency_ms": latency_ms,
        "raw_response": body,
        "error": None,
    }


def _normalize_candidate(candidate: dict[str, Any], fallback_rank: int) -> dict[str, Any]:
    """保留当前 Java 响应中的稳定标识、排序和审计字段。"""

    return {
        "rank": candidate.get("rank", fallback_rank),
        "app_id": candidate.get("appId"),
        "score": candidate.get("score"),
        "service_name": candidate.get("serviceName"),
        "entry_type": candidate.get("entryType"),
    }


def _request_json(method: str, url: str, body: dict[str, Any] | None,
    timeout_seconds: float) -> dict[str, Any]:
    """发送 JSON 请求并统一转换 HTTP 错误，便于报告记录真实失败原因。"""

    data = None if body is None else json.dumps(body, ensure_ascii=False).encode("utf-8")
    headers = {"Accept": "application/json"}
    if data is not None:
        headers["Content-Type"] = "application/json"
    request = Request(url, data=data, headers=headers, method=method)
    try:
        with urlopen(request, timeout=timeout_seconds) as response:
            return {"status_code": response.status, "body": _read_json(response.read())}
    except HTTPError as exception:
        return {"status_code": exception.code, "body": _read_json(exception.read())}
    except URLError as exception:
        raise RuntimeError(f"请求失败：{exception.reason}") from exception


def _read_json(content: bytes) -> Any:
    """解析响应 JSON；非 JSON 内容保留原文，防止错误信息丢失。"""

    text = content.decode("utf-8", errors="replace")
    try:
        return json.loads(text)
    except json.JSONDecodeError:
        return text


def _build_report(case_file: Path, endpoint: str, health: dict[str, Any],
    results: list[dict[str, Any]], recall_k: int) -> dict[str, Any]:
    """汇总包含请求失败的全量 Case，避免通过丢弃失败提高准确率。"""

    total = len(results)
    completed = [item for item in results if item["execution_status"] == "completed"]
    latencies = sorted(item["latency_ms"] for item in results)
    return {
        "eval_name": "当前项目服务入口定位检索评测",
        "evaluation_layer": "rag-service",
        "case_file": _display_path(case_file),
        "generated_at": datetime.now(timezone.utc).isoformat(),
        "endpoint": endpoint,
        "health": health,
        "metrics": _calculate_metrics(results, total, len(completed), latencies, recall_k),
        "cases": results,
        "measurement_note": (
            "直接比较 rag-service 真实接口返回的候选与隐藏 Ground Truth，"
            "不代表完整 Agent 的工具决策能力。"
        ),
    }


def _build_infrastructure_report(case_file: Path, endpoint: str, health: dict[str, Any],
    cases: list[dict[str, Any]], recall_k: int) -> dict[str, Any]:
    """依赖未就绪时生成无能力分数报告，区分基础设施问题和检索失败。"""

    return {
        "eval_name": "当前项目服务入口定位检索评测",
        "evaluation_layer": "rag-service",
        "case_file": _display_path(case_file),
        "generated_at": datetime.now(timezone.utc).isoformat(),
        "endpoint": endpoint,
        "health": health,
        "metrics": {
            "case_count": len(cases),
            "evaluated_case_count": 0,
            "entry_service_hit_at_1": None,
            f"entry_service_recall_at_{recall_k}": None,
            f"entry_service_mrr_at_{recall_k}": None,
            "error_count": None,
        },
        "cases": [],
        "measurement_note": "rag-service 不可用，未执行 Case；本次不产出能力分数。",
    }


def _calculate_metrics(results: list[dict[str, Any]], total: int, evaluated: int,
    latencies: list[int], recall_k: int) -> dict[str, Any]:
    """计算 Hit@1、Recall@K、MRR@K、稳定性和延迟指标。"""

    hit_count = sum(bool(item["entry_service_hit_at_1"]) for item in results)
    recall_count = sum(bool(item["entry_service_recall_at_k"]) for item in results)
    mrr_sum = sum(float(item["entry_service_mrr_at_k"]) for item in results)
    return {
        "case_count": total,
        "evaluated_case_count": evaluated,
        "entry_service_hit_at_1": _rate(hit_count, total),
        f"entry_service_recall_at_{recall_k}": _rate(recall_count, total),
        f"entry_service_mrr_at_{recall_k}": _rate(mrr_sum, total),
        "no_result_count": sum(not item["returned_candidates"] for item in results),
        "error_count": sum(bool(item["error"]) for item in results),
        "average_latency_ms": round(sum(latencies) / total) if total else None,
        "p95_latency_ms": _percentile95(latencies),
    }


def _rate(numerator: float, denominator: int) -> float | None:
    """计算比例；没有可用样本时返回空值而不是伪造零分。"""

    return numerator / denominator if denominator else None


def _percentile95(values: list[int]) -> int | None:
    """按最近邻方式计算 P95，适合评测报告中的小样本延迟。"""

    if not values:
        return None
    index = max(0, (len(values) * 95 + 99) // 100 - 1)
    return values[index]


def _elapsed_millis(started_at: float) -> int:
    """把单调时钟转换成四舍五入后的毫秒耗时。"""

    return round((time.perf_counter() - started_at) * 1000)


def _display_path(path: Path) -> str:
    """优先记录仓库内相对路径，避免报告绑定当前机器的绝对目录。"""

    resolved_path = path.resolve()
    try:
        return str(resolved_path.relative_to(Path.cwd().resolve()))
    except ValueError:
        return str(resolved_path)


def _write_report(report: dict[str, Any], output_dir: Path) -> dict[str, str]:
    """同时写出 JSON 原始报告和便于阅读的 Markdown 摘要。"""

    output_dir.mkdir(parents=True, exist_ok=True)
    json_path = output_dir / "report.json"
    markdown_path = output_dir / "report.md"
    json_path.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    markdown_path.write_text(_render_markdown(report), encoding="utf-8")
    return {"json": str(json_path), "markdown": str(markdown_path)}


def _render_markdown(report: dict[str, Any]) -> str:
    """把关键指标和每条 Case 的排名写成 Markdown。"""

    metrics = report["metrics"]
    recall_metrics = [key for key in metrics if key.startswith("entry_service_recall_at_")]
    mrr_metrics = [key for key in metrics if key.startswith("entry_service_mrr_at_")]
    lines = [
        "# 当前项目服务入口定位检索评测结果",
        "",
        f"- 评测层：{report['evaluation_layer']}",
        f"- 健康状态：{report['health'].get('status')}",
        f"- Case 数：{metrics['case_count']}",
        f"- 可评测 Case 数：{metrics['evaluated_case_count']}",
        f"- 入口服务 Hit@1：{_format_rate(metrics['entry_service_hit_at_1'])}",
        f"- 入口服务 Recall@K：{_format_rate(metrics[recall_metrics[0]]) if recall_metrics else 'N/A'}",
        f"- 入口服务 MRR@K：{_format_rate(metrics[mrr_metrics[0]]) if mrr_metrics else 'N/A'}",
        f"- 请求错误数：{metrics.get('error_count')}",
        f"- 平均耗时：{metrics.get('average_latency_ms', 'N/A')} ms",
        f"- P95 耗时：{metrics.get('p95_latency_ms', 'N/A')} ms",
        "",
        "## Case 明细",
        "",
    ]
    for item in report["cases"]:
        status = "命中" if item["entry_service_hit_at_1"] else "未命中"
        lines.append(
            f"- `{item['case_id']}`：{status}；目标 `{item['target_entry_service']}`；"
            f"Top1 `{item['returned_top1'] or '无'}`；目标排名 `{item['target_rank'] or '无'}`"
        )
    return "\n".join(lines) + "\n"


def _format_rate(value: float | None) -> str:
    """格式化百分比指标。"""

    return "N/A" if value is None else f"{value:.2%}"


def _parse_args() -> argparse.Namespace:
    """解析当前项目评测所需的接口、超时和报告参数。"""

    parser = argparse.ArgumentParser(description="评估当前项目 rag-service 的服务入口定位能力")
    parser.add_argument("--case-file", type=Path, default=DEFAULT_CASE_FILE)
    parser.add_argument("--output-dir", type=Path, default=None)
    parser.add_argument("--endpoint", default=DEFAULT_ENDPOINT)
    parser.add_argument("--health-url", default=DEFAULT_HEALTH_URL)
    parser.add_argument("--timeout-seconds", type=float, default=60.0)
    parser.add_argument("--recall-k", type=int, default=3)
    return parser.parse_args()


def main() -> None:
    """执行命令行评测并输出报告位置。"""

    args = _parse_args()
    if args.recall_k < 1:
        raise SystemExit("--recall-k 必须大于 0")
    run_name = datetime.now().strftime("%Y%m%d_%H%M%S")
    output_dir = args.output_dir or REPORT_ROOT / run_name
    report = run_eval(args.case_file, output_dir, args.endpoint, args.health_url,
        args.timeout_seconds, args.recall_k)
    print(f"入口服务 Hit@1：{_format_rate(report['metrics']['entry_service_hit_at_1'])}")
    print(f"报告：{report['report_paths']['markdown']}")
    if report["health"].get("status") != "healthy":
        raise SystemExit(2)


if __name__ == "__main__":
    main()
