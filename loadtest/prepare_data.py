#!/usr/bin/env python3
"""离线准备、校验压测数据，并可从现有 MCP Boot JAR 派生独立数据版本。

不连接服务、不调用模型、不改源码默认数据、不启动压测。生成物写入新的目录，拒绝覆盖。
"""

import argparse
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import re
import subprocess
import zipfile


ROOT = Path(__file__).resolve().parents[1]
MOCK = ROOT / "app/mcp-server/src/main/resources/mock"
APP_ID = "open.bangumi.view-gateway"
BASE_TRACE = "839dd2f5-3882-42e4-41cb-911ba7e7bfcd"
SCENARIO = "scenario-uat_baseline_release_regression.json"
COMMIT = "efdc10d5b5786b07594e231a8318181fad22a9e3"


def read_json(path):
    """读取 UTF-8 JSON；结构或编码错误直接失败，避免悄悄生成残缺数据。"""
    return json.loads(path.read_text(encoding="utf-8"))


def write_json(path, value):
    """创建 JSON 文件及父目录，保留中文便于人工核对。"""
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def sha256(path):
    """流式计算文件摘要，避免读取大 JAR 时一次占用整份文件的内存。"""
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def contained_path(root, relative):
    """校验资源路径留在指定目录，拒绝绝对路径和父目录越界。"""
    path = (root / relative).resolve()
    if Path(relative).is_absolute() or root.resolve() not in path.parents:
        raise ValueError("资源路径越界: " + relative)
    return path


def source_inventory():
    """统计已存在的资源，只返回计数和摘要，不读取或输出任何凭据正文。"""
    snapshots = read_json(MOCK / "code_repository_snapshots.json")
    player = (MOCK / "player_rpc_logs.txt").read_text(encoding="utf-8")
    auth = (MOCK / "playauth_rpc_logs.txt").read_text(encoding="utf-8")
    scenarios = list(MOCK.glob("scenario-*.json"))
    return {
        "supported_apps": len(read_json(MOCK / "supported_apps.json")),
        "explicit_scenarios": len(scenarios),
        "explicit_scenario_logs": sum(len(read_json(p)) for p in scenarios),
        "player_log_lines": len(player.splitlines()),
        "player_distinct_traces": len(set(re.findall(r"traceid='([^']+)'", player))),
        "playauth_log_lines": len(auth.splitlines()),
        "playauth_distinct_traces": len(set(re.findall(r"traceid='([^']+)'", auth))),
        "code_apps": len(snapshots),
        "code_versions": sum(len(v["versions"]) for v in snapshots.values()),
        "code_resource_files": len(list((MOCK / "source-code").rglob("*.java"))),
        "rag_source_documents": len(list((ROOT / "app/rag-service/src/main/resources/docs/服务说明文档").glob("*.md"))),
        "main_eval_cases": len(read_json(ROOT / "eval/排障端到端评测/cases.json")["cases"]),
    }


def prepare_code(output, file_count, lines_per_file):
    """保留原根因文件，并加入可搜索的大量代码资源；两个版本均引用固定资源快照。"""
    manifest = read_json(MOCK / "code_repository_snapshots.json")
    additions = []
    for index in range(file_count):
        filename = "LoadFixture%04d.java" % index
        resource = "mock/source-code/loadtest/" + filename
        lines = ["package loadtest.fixture;", "/** Synthetic capacity fixture; never production source. */",
                 "public final class LoadFixture%04d {" % index]
        for line in range(lines_per_file - 4):
            marker = "LOADTEST_SEARCH_COMMON LOADTEST_SEARCH_%04d row_%04d" % (index, line)
            lines.append('    private static final String VALUE_%04d = "%s";' % (line, marker))
        lines.append("}")
        target = contained_path(output / "mcp-resources", resource)
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text("\n".join(lines) + "\n", encoding="utf-8")
        additions.append({"path": "loadtest/fixture/" + filename, "resource": resource})
    for repository in manifest.values():
        for version in repository["versions"]:
            for file in version["files"]:
                resource = file["resource"]
                target = contained_path(output / "mcp-resources", resource)
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(contained_path(ROOT / "app/mcp-server/src/main/resources", resource).read_bytes())
            version["files"].extend(additions)
    write_json(output / "mcp-resources/mock/code_repository_snapshots.json", manifest)


def prepare_logs(output, trace_count, logs_per_trace):
    """复制已有代码排障事实，增加独立 Trace；保留相对时间，证据放在各 Trace 尾部。"""
    original = read_json(MOCK / SCENARIO)
    generated = []
    for index in range(trace_count):
        trace = "loadtest-code-%06d" % index
        for sequence in range(logs_per_trace):
            row = dict(original[sequence - (logs_per_trace - len(original))]
                       if sequence >= logs_per_trace - len(original) else original[0])
            row.update({"traceId": trace, "request_id": "loadtest-request-%06d" % index,
                        "span_id": "%016x" % (sequence + 1), "secondsAgo": 180})
            row.pop("trace_id", None)
            if sequence < logs_per_trace - len(original):
                row["log.msg"] = "loadtest normal request step=%04d " % sequence + "x" * 240
            generated.append(row)
    write_json(output / "mcp-resources/mock" / SCENARIO, original + generated)


def prepare_cases(output, trace_count):
    """从已有开发 Case 派生负载输入；质量答案留在原评测目录，不发给模型。"""
    source = read_json(ROOT / "eval/排障端到端评测/cases.json")["cases"]
    by_id = {case["case_id"]: case for case in source}
    workload = read_json(ROOT / "loadtest/workloads.json")
    cases = []
    for group in workload["groups"]:
        for case_id in group.get("case_ids", []):
            item = by_id[case_id]
            user_input = item["user_input"]
            content = "\n".join(user_input) if isinstance(user_input, list) else user_input
            cases.append({"case_id": case_id, "group": group["name"], "mode": group["mode"],
                          "content": content, "source_case_id": case_id})
        for index, query in enumerate(group.get("queries", [])):
            cases.append({"case_id": "LOAD-KNOWLEDGE-%02d" % index, "group": group["name"],
                          "mode": group["mode"], "content": query})
    base = next(case for case in cases if case["group"] == "code")
    include_generated = next(group for group in workload["groups"] if group["name"] == "code")
    for index in range(trace_count if include_generated.get("include_generated_traces") else 0):
        cases.append({**base, "case_id": "LOAD-CODE-%06d" % index,
                      "content": base["content"].replace(BASE_TRACE, "loadtest-code-%06d" % index),
                      "requires_generated_mcp_data": True})
    write_json(output / "agent-cases.json", {"cases": cases, "workload": workload})
    assembler = next(file["path"] for file in read_json(MOCK / "code_repository_snapshots.json")[APP_ID]
                     ["versions"][0]["files"] if file["path"].endswith("ViewResponseAssembler.java"))
    tools = [
        {"name": "query_log_list_by_tracelog", "arguments": {"trace_id": "loadtest-code-000000", "app_ids": [APP_ID]}},
        {"name": "query_service_release_history", "arguments": {"app_id": APP_ID, "env": "uat", "from_time": "now-15m", "to_time": "now"}},
        {"name": "search_code", "arguments": {"app_id": APP_ID, "commit_id": COMMIT, "query": "LOADTEST_SEARCH_COMMON", "maximum_results": 50}},
        {"name": "read_code_file", "arguments": {"app_id": APP_ID, "commit_id": COMMIT, "file_path": assembler, "start_line": 1, "end_line": 21}},
        {"name": "read_code_file", "arguments": {"app_id": APP_ID, "commit_id": COMMIT, "file_path": "loadtest/fixture/LoadFixture0000.java", "start_line": 1, "end_line": 200}},
    ]
    write_json(output / "mcp-tool-requests.json", {"tools": tools})


def prepare_payloads(output):
    """生成精确 UTF-8 字节数的工具业务信封；MCP 外层序列化大小由执行器另行测量。"""
    sizes = read_json(ROOT / "loadtest/dependency_profiles.json")["tool_result_body_bytes"]
    for size in sizes:
        data = {"status": "SUCCESS", "description": "工具执行成功", "result": {"content": ""}}
        raw = json.dumps(data, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        data["result"]["content"] = "x" * (size - len(raw))
        path = output / "tool-payloads" / ("result-%d.json" % size)
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(json.dumps(data, ensure_ascii=False, separators=(",", ":")).encode("utf-8"))


def preparation_input_files():
    """列出本次源码、构建和准备配置输入，生成与验收共享同一规则，检测新增及删除文件。"""
    inputs = [p for p in (ROOT / "app").rglob("*")
              if p.is_file() and "src" in p.relative_to(ROOT).parts and p.suffix in (".java", ".yml", ".sql", ".json", ".md", ".txt", ".lua")]
    inputs.extend(p for p in (ROOT / "lib").rglob("*") if p.is_file()
                  and "src" in p.relative_to(ROOT).parts and p.suffix in (".java", ".yml", ".properties", ".imports"))
    inputs.extend(p for p in (ROOT / "loadtest").rglob("*") if p.is_file()
                  and "__pycache__" not in p.parts and p.suffix in (".py", ".java", ".json", ".yml", ".md"))
    inputs.extend((ROOT / "app").glob("*/build.gradle"))
    inputs.extend([ROOT / "build.gradle", ROOT / "settings.gradle", ROOT / "gradle.properties",
                   ROOT / "lib/observability/build.gradle", ROOT / "gradle/wrapper/gradle-wrapper.properties"])
    inputs.extend([ROOT / "eval/排障端到端评测/cases.json", ROOT / "compose.yml",
                   ROOT / "compose.observability.yml", ROOT / "observability/prometheus.yml"])
    return sorted(set(inputs))


def prepare(output, trace_count, logs_per_trace, code_files, code_lines):
    """1、检查参数与输出目录；2、生成隔离数据；3、记录摘要和来源；4、离线校验。"""
    if output.exists():
        raise ValueError("输出目录已存在，拒绝覆盖；请选择新批次目录")
    if not (1 <= trace_count <= 512 and 8 <= logs_per_trace <= 200
            and 1 <= code_files <= 256 and 200 <= code_lines <= 2000):
        raise ValueError("数据规模超过离线准备的有界范围")
    output.mkdir(parents=True)
    prepare_code(output, code_files, code_lines)
    prepare_logs(output, trace_count, logs_per_trace)
    prepare_cases(output, trace_count)
    prepare_payloads(output)
    inputs = preparation_input_files()
    try:
        head = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    except (subprocess.CalledProcessError, FileNotFoundError):
        head = "unavailable"
    manifest = {
        "version": "loadtest-v1", "prepared_at": datetime.now(timezone.utc).isoformat(),
        "repository_head": head, "source_tree_note": "当前工作区包含未提交改动，HEAD 不等于运行版本；以输入摘要和执行时构建镜像摘要绑定。",
        "existing_data": source_inventory(),
        "generated": {"trace_count": trace_count, "logs_per_trace": logs_per_trace,
                      "code_files": code_files, "code_lines_per_file": code_lines},
        "runtime_verified": False,
        "input_sha256": {str(p.relative_to(ROOT)): sha256(p) for p in sorted(set(inputs))},
        "file_sha256": {str(p.relative_to(output)): sha256(p) for p in sorted(output.rglob("*")) if p.is_file()},
    }
    write_json(output / "manifest.json", manifest)
    validate(output)


def validate(output, check_source=False):
    """核对文件摘要、代码引用、Trace 数量、字节边界和输入，任何缺项直接失败。"""
    manifest = read_json(output / "manifest.json")
    if check_source:
        current = {str(path.relative_to(ROOT)) for path in preparation_input_files()}
        if current != set(manifest["input_sha256"]):
            raise ValueError("源文件集合已变化，请生成新批次")
        for relative, expected in manifest["input_sha256"].items():
            path = contained_path(ROOT, relative)
            if not path.is_file() or sha256(path) != expected:
                raise ValueError("源文件已变化，请生成新批次: " + relative)
    for relative, expected in manifest["file_sha256"].items():
        if sha256(contained_path(output, relative)) != expected:
            raise ValueError("文件摘要不一致: " + relative)
    resource_root = output / "mcp-resources"
    snapshots = read_json(resource_root / "mock/code_repository_snapshots.json")
    for repository in snapshots.values():
        for version in repository["versions"]:
            paths = [file["path"] for file in version["files"]]
            if len(paths) != len(set(paths)):
                raise ValueError("代码文件路径重复")
            for file in version["files"]:
                if not contained_path(resource_root, file["resource"]).is_file():
                    raise ValueError("代码资源缺失: " + file["resource"])
    logs = read_json(resource_root / "mock" / SCENARIO)
    generated = [row for row in logs if row.get("traceId", "").startswith("loadtest-code-")]
    sizes = manifest["generated"]
    if len(generated) != sizes["trace_count"] * sizes["logs_per_trace"]:
        raise ValueError("生成日志数量不符")
    traces = {row["traceId"] for row in generated}
    cases = read_json(output / "agent-cases.json")["cases"]
    if len({case["case_id"] for case in cases}) != len(cases):
        raise ValueError("Case ID 重复")
    for case in cases:
        if case.get("requires_generated_mcp_data"):
            found = re.search(r"loadtest-code-\d+", case["content"])
            if not found or found.group() not in traces:
                raise ValueError("Case 没有对应 Trace 数据")
    for path in (output / "tool-payloads").glob("*.json"):
        if path.stat().st_size != int(path.stem.removeprefix("result-")):
            raise ValueError("工具信封字节数不符")
        read_json(path)
    print(json.dumps({"offline_validation": "PASS", "runtime_verified": False, "source_verified": check_source,
                      "cases": len(cases), "generated_traces": len(traces),
                      "generated_logs": len(generated), "output": str(output)}, ensure_ascii=False))


def package_mcp(data, source_jar, target_jar):
    """只替换 Boot JAR 内的 Mock 资源，生成独立压测 JAR，保留原 JAR 并记录变更摘要。"""
    validate(data)
    report_path = target_jar.with_suffix(".package.json")
    if source_jar.resolve() == target_jar.resolve() or target_jar.exists() or report_path.exists():
        raise ValueError("派生 JAR 或报告已存在，拒绝覆盖")
    overlay = {"BOOT-INF/classes/" + str(p.relative_to(data / "mcp-resources")): p
               for p in (data / "mcp-resources").rglob("*") if p.is_file()}
    with zipfile.ZipFile(source_jar) as source:
        names = source.namelist()
        if len(set(names)) != len(names) or "BOOT-INF/classes/mock/code_repository_snapshots.json" not in names:
            raise ValueError("输入不是预期的唯一条目 MCP Boot JAR")
        if any(name.upper().startswith("META-INF/") and name.upper().endswith((".SF", ".RSA", ".DSA")) for name in names):
            raise ValueError("不修改已签名 JAR，请先构建专用压测产物")
        target_jar.parent.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(target_jar, "x") as target:
            for item in source.infolist():
                if item.filename not in overlay:
                    target.writestr(item, source.read(item.filename))
            for name, path in sorted(overlay.items()):
                target.write(path, name, compress_type=zipfile.ZIP_DEFLATED)
    with zipfile.ZipFile(source_jar) as source, zipfile.ZipFile(target_jar) as target:
        unchanged = set(source.namelist()) - set(overlay)
        for name in unchanged:
            if source.read(name) != target.read(name):
                raise ValueError("非数据条目发生变化: " + name)
    write_json(report_path, {"source_jar_sha256": sha256(source_jar), "target_jar_sha256": sha256(target_jar),
                            "data_manifest_sha256": sha256(data / "manifest.json"),
                            "changed_or_added_resources": sorted(overlay),
                            "non_mock_entries_unchanged": True, "runtime_verified": False})
    print(json.dumps({"packaged": str(target_jar), "runtime_verified": False}, ensure_ascii=False))


def main():
    """解析离线子命令；所有输出均由调用方显式指定，不执行网络和服务管理操作。"""
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    prep = commands.add_parser("prepare")
    prep.add_argument("--output", type=Path, required=True)
    prep.add_argument("--traces", type=int, default=64)
    prep.add_argument("--logs-per-trace", type=int, default=24)
    prep.add_argument("--code-files", type=int, default=64)
    prep.add_argument("--code-lines", type=int, default=512)
    check = commands.add_parser("validate")
    check.add_argument("--data", type=Path, required=True)
    check.add_argument("--check-source", action="store_true")
    package = commands.add_parser("package-mcp")
    package.add_argument("--data", type=Path, required=True)
    package.add_argument("--source-jar", type=Path, required=True)
    package.add_argument("--target-jar", type=Path, required=True)
    args = parser.parse_args()
    if args.command == "prepare":
        prepare(args.output.resolve(), args.traces, args.logs_per_trace, args.code_files, args.code_lines)
    elif args.command == "validate":
        validate(args.data.resolve(), args.check_source)
    else:
        package_mcp(args.data.resolve(), args.source_jar.resolve(), args.target_jar.resolve())


if __name__ == "__main__":
    main()
