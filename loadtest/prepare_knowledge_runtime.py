#!/usr/bin/env python3
"""向明确指定的隔离 RAG 串行入库已准备文档，回读核验；不压测、不提交 Agent 任务。"""

import argparse
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import time
import urllib.error
import urllib.parse
import urllib.request

from check_runtime_ready import base_url


def load_documents(directory):
    """先核验全部原文摘要、ID 与数量，再允许 HTTP 入库，避免使用变化后的材料。"""
    manifest = json.loads((directory / "manifest.json").read_text())
    documents = [json.loads(line) for line in (directory / "ingestion-requests.jsonl").read_text().splitlines()
                 if line.strip()]
    entries = manifest["document_manifest"]
    expected = {entry["document_id"]: entry for entry in entries}
    if not 0 < len(documents) <= 48 or len(documents) != manifest["documents"] \
            or len(expected) != len(entries) or len(documents) != len(expected):
        raise ValueError("入库材料数量不一致或超过本次准备的 48 份文档范围")
    seen = set()
    for document in documents:
        identifier = document["documentId"]
        digest = hashlib.sha256(document["content"].encode("utf-8")).hexdigest()
        if identifier in seen or identifier not in expected or document["knowledgeBaseId"] != "service-description" \
                or digest != expected[identifier]["sha256"]:
            raise ValueError("知识文档 ID、知识库或正文摘要不一致")
        seen.add(identifier)
    if sum(entry["chunks"] for entry in entries) != manifest["chunks"]:
        raise ValueError("知识分块总数不一致")
    return documents, expected


def prepare(args):
    """1、验证材料；2、检查远端全部已有文档；3、只补缺失；4、回读正文与分块；5、记录证据。"""
    if args.output.exists():
        raise ValueError("运行验收目录已存在，拒绝覆盖")
    documents, expected = load_documents(args.data)
    headers = json.loads(args.headers_file.read_text()) if args.headers_file else {}
    args.output.mkdir(parents=True, mode=0o700)
    report = {"started_at": datetime.now(timezone.utc).isoformat(), "verification": "FAIL",
              "all_ready": False, "load_test_started": False, "agent_tasks_submitted": 0,
              "document_import_requests_attempted": 0, "documents_verified": [], "existing_documents_reused": 0,
              "note": "新文档入库会调用 RAG 所配置的真实 Embedding；本脚本不推断供应商实际调用次数。"}
    deadline = time.monotonic() + args.deadline

    def request(path, body=None):
        """串行有截止时间的请求；限制回读大小，身份仅驻留内存，不保存原文或远端错误正文。"""
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise TimeoutError("知识准备总时间已到")
        data = None if body is None else json.dumps(body, ensure_ascii=False).encode("utf-8")
        target = urllib.request.Request(args.rag_url + path, data=data,
                                        headers={**headers, "Content-Type": "application/json"})
        with urllib.request.urlopen(target, timeout=min(args.timeout, remaining)) as response:
            raw = response.read(4 * 1024 * 1024 + 1)
            if len(raw) > 4 * 1024 * 1024:
                raise ValueError("知识回读响应超过 4MiB")
            return json.loads(raw)

    def matches(remote, document):
        """已存在正文和元数据必须完全一致；禁止将一次准备验收变成覆盖已有知识。"""
        return all(remote.get(key) == document.get(key) for key in
                   ("documentId", "knowledgeBaseId", "title", "content", "sourceUri", "documentVersion"))

    try:
        if request("/actuator/health").get("status") != "UP":
            raise ValueError("RAG 尚未健康")
        # 当前 RAG 缺失单文档会抛 IllegalArgumentException，不能把任意 500 当作“文档不存在”。
        remote_documents = request("/internal/v1/rag/documents?knowledgeBaseId=service-description")
        existing = {item["documentId"] for item in remote_documents}
        if len(existing) != len(remote_documents) or not existing.issubset(expected):
            raise ValueError("远端知识库包含重复或不属于本次准备的文档，未执行写入")
        missing = set()
        # 先核对全部文档，发现任意冲突就停止，避免已经写入部分文档后才发现覆盖风险。
        for document in documents:
            identifier = document["documentId"]
            if identifier not in existing:
                missing.add(identifier)
                continue
            path = "/internal/v1/rag/documents/" + urllib.parse.quote(identifier, safe="")
            query = "?knowledgeBaseId=service-description"
            remote = request(path + query)
            if not matches(remote, document) or remote.get("status") != "READY":
                raise ValueError("远端文档与准备材料冲突，未执行覆盖")
        for document in documents:
            identifier = document["documentId"]
            if identifier in missing:
                report["document_import_requests_attempted"] += 1
                result = request("/internal/v1/rag/documents/index", document)
                if result.get("documentId") != identifier or result.get("chunkCount") != expected[identifier]["chunks"]:
                    raise ValueError("入库响应与准备材料不一致")
            else:
                report["existing_documents_reused"] += 1
            path = "/internal/v1/rag/documents/" + urllib.parse.quote(identifier, safe="")
            query = "?knowledgeBaseId=service-description"
            remote = request(path + query)
            chunks = request(path + "/chunks" + query)
            # ES 文档 GET 是实时读取，Chunk 搜索需要等待 refresh；只重试回读，不重复付费入库。
            visible_until = min(deadline, time.monotonic() + 5)
            while len(chunks) != expected[identifier]["chunks"] and time.monotonic() < visible_until:
                time.sleep(0.25)
                chunks = request(path + "/chunks" + query)
            if not matches(remote, document) or remote.get("status") != "READY" \
                    or remote.get("chunkCount") != expected[identifier]["chunks"] \
                    or not remote.get("embeddingModel") or not remote.get("chunkStrategyVersion") \
                    or len(chunks) != expected[identifier]["chunks"] \
                    or len({chunk["chunkId"] for chunk in chunks}) != len(chunks):
                raise ValueError("正文、分块数量或模型版本回读校验失败")
            report["documents_verified"].append({"document_id": identifier,
                "content_sha256": expected[identifier]["sha256"], "chunks": len(chunks),
                "embedding_model": remote["embeddingModel"], "chunk_strategy_version": remote["chunkStrategyVersion"]})
        report.update(verification="PASS", document_content_verified=True, chunk_count_verified=True,
                      vector_values_verified=False, retrieval_verified=False)
        return 0
    except Exception as error:
        report["error_type"] = type(error).__name__
        if type(error) is ValueError:
            report["validation_error"] = str(error)
        if isinstance(error, urllib.error.HTTPError):
            report["http_status"] = error.code
        return 1
    finally:
        report["finished_at"] = datetime.now(timezone.utc).isoformat()
        (args.output / "verification.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
        print(json.dumps(report, ensure_ascii=False))


def main():
    """只接受显式隔离目标和新目录；调用前需已配置该环境的 Embedding，默认不执行检索或 Agent。"""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--rag-url", required=True, type=base_url)
    parser.add_argument("--data", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--headers-file", type=Path)
    parser.add_argument("--timeout", type=float, default=60)
    parser.add_argument("--deadline", type=float, default=600)
    args = parser.parse_args()
    if not 0 < args.timeout <= 120 or not 0 < args.deadline <= 1800:
        parser.error("单次超时应在 0~120 秒，总截止时间应在 0~1800 秒")
    raise SystemExit(prepare(args))


if __name__ == "__main__":
    main()
