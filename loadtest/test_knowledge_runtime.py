"""验证知识准备只补缺失、回读实际正文，并在失败时保留真实状态；不调用外部服务。"""

import argparse
from contextlib import redirect_stdout
import hashlib
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import urllib.error

import prepare_knowledge_runtime as preparation


class KnowledgeRuntimeTests(unittest.TestCase):
    """用请求替身检查写入边界、失败留证和重跑行为，不启动 HTTP 服务或真实模型。"""

    def setUp(self):
        """创建两份可核验原文和独立输出目录，远端字典只属于当前用例。"""
        self.temporary = tempfile.TemporaryDirectory()
        self.root = Path(self.temporary.name)
        self.data = self.root / "data"
        self.data.mkdir()
        self.documents = [{"documentId": name, "knowledgeBaseId": "service-description", "title": name,
                           "content": "正文 " + name, "sourceUri": "fixture:" + name, "documentVersion": 1}
                          for name in ("one", "two")]
        manifest = {"documents": 2, "chunks": 4, "document_manifest": [
            {"document_id": d["documentId"], "chunks": 2,
             "sha256": hashlib.sha256(d["content"].encode()).hexdigest()} for d in self.documents]}
        (self.data / "manifest.json").write_text(json.dumps(manifest))
        (self.data / "ingestion-requests.jsonl").write_text("\n".join(json.dumps(d) for d in self.documents))
        self.remote = {}
        self.requests = []
        self.args = argparse.Namespace(data=self.data, output=self.root / "output", headers_file=None,
                                       rag_url="http://isolated-rag", deadline=30, timeout=1)

    def tearDown(self):
        """只清理用例私有临时目录。"""
        self.temporary.cleanup()

    def ready(self, document):
        """构造与实际 RAG 管理接口同字段的 READY 文档响应。"""
        return {**document, "chunkCount": 2, "status": "READY", "embeddingModel": "fixture-model",
                "chunkStrategyVersion": "fixture-version"}

    def http(self, request, timeout):
        """模拟标准索引/管理接口，同时记录写入请求数和精确路径。"""
        self.requests.append(request)
        path = request.full_url.split("http://isolated-rag", 1)[1]
        if path == "/actuator/health":
            value = {"status": "UP"}
        elif path == "/internal/v1/rag/documents?knowledgeBaseId=service-description":
            value = list(self.remote.values())
        elif request.data:
            document = json.loads(request.data)
            self.remote[document["documentId"]] = self.ready(document)
            value = {"documentId": document["documentId"], "chunkCount": 2}
        else:
            identifier = path.split("/documents/")[1].split("/")[0].split("?")[0]
            value = [{"chunkId": identifier + "-1"}, {"chunkId": identifier + "-2"}] \
                if "/chunks?" in path else self.remote[identifier]
        return io.BytesIO(json.dumps(value).encode())

    def run_preparation(self, response=None):
        """捕获控制台证据并验证报告可读，不产生真实 HTTP 请求。"""
        with patch("prepare_knowledge_runtime.urllib.request.urlopen", side_effect=response or self.http), \
                redirect_stdout(io.StringIO()):
            status = preparation.prepare(self.args)
        report = json.loads((self.args.output / "verification.json").read_text())
        return status, report

    def test_missing_documents_are_imported_then_read_back(self):
        """新原文经标准接口串行写入，回读通过仍不能误报向量/检索/整体就绪。"""
        status, report = self.run_preparation()
        self.assertEqual(status, 0)
        self.assertEqual(report["document_import_requests_attempted"], 2)
        self.assertEqual(len(report["documents_verified"]), 2)
        self.assertFalse(report["all_ready"])
        self.assertFalse(report["vector_values_verified"])
        self.assertFalse(report["retrieval_verified"])

    def test_existing_documents_are_reused_without_paid_reimport(self):
        """已存在且完全一致的 READY 文档不重复请求 Embedding。"""
        self.remote = {d["documentId"]: self.ready(d) for d in self.documents}
        status, report = self.run_preparation()
        self.assertEqual(status, 0)
        self.assertEqual(report["document_import_requests_attempted"], 0)
        self.assertFalse(any(r.data for r in self.requests))
        self.assertEqual(report["existing_documents_reused"], 2)

    def test_delayed_chunk_visibility_retries_reads_without_reimport(self):
        """实时文档已 READY 而搜索尚未刷新时，只重试回读，不重复生成向量。"""
        waiting = set()

        def delayed(request, timeout):
            if "/chunks?" in request.full_url and request.full_url not in waiting:
                waiting.add(request.full_url)
                return io.BytesIO(b"[]")
            return self.http(request, timeout)

        with patch("prepare_knowledge_runtime.time.sleep"):
            status, report = self.run_preparation(delayed)
        self.assertEqual(status, 0)
        self.assertEqual(len(waiting), 2)
        self.assertEqual(report["document_import_requests_attempted"], 2)

    def test_conflicting_existing_document_stops_before_any_import(self):
        """后一个文档冲突也必须在写入第一个缺失文档之前停止。"""
        document = self.documents[1]
        self.remote[document["documentId"]] = {**self.ready(document), "content": "其他已有内容"}
        status, report = self.run_preparation()
        self.assertEqual(status, 1)
        self.assertEqual(report["document_import_requests_attempted"], 0)
        self.assertFalse(any(r.data for r in self.requests))

    def test_network_failure_is_saved_without_claiming_model_calls(self):
        """环境未就绪时只记录失败类别，不把请求正文或凭据写进报告。"""
        def fail(request, timeout):
            raise urllib.error.URLError("private-remote-error")
        status, report = self.run_preparation(fail)
        self.assertEqual(status, 1)
        self.assertEqual(report["verification"], "FAIL")
        self.assertNotIn("private-remote-error", json.dumps(report))
        self.assertEqual(report["document_import_requests_attempted"], 0)

    def test_tampered_source_rejected_before_http_or_output(self):
        """摘要失配在所有写入和网络请求之前拒绝。"""
        (self.data / "ingestion-requests.jsonl").write_text("\n".join(
            json.dumps({**d, "content": "changed"}) for d in self.documents))
        with patch("prepare_knowledge_runtime.urllib.request.urlopen") as http:
            with self.assertRaises(ValueError):
                preparation.prepare(self.args)
            http.assert_not_called()
        self.assertFalse(self.args.output.exists())


if __name__ == "__main__":
    unittest.main()
