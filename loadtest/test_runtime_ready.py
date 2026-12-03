"""验证只读环境检查不会误报整体就绪，也不会提交任务或调用模型。"""

import argparse
from contextlib import redirect_stdout
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import check_runtime_ready


class RuntimeReadinessTests(unittest.TestCase):
    """使用 HTTP 请求工厂替身验证检查逻辑，不创建监听端口。"""

    def arguments(self, output):
        """为每例生成独立的输出路径和不包含凭据的测试地址。"""
        return argparse.Namespace(agent_url="http://agent", mcp_url="http://mcp", rag_url="http://rag",
                                  headers_file=None, output=output, expected_documents=48, timeout=1)

    def test_healthy_metadata_does_not_claim_real_task_readiness(self):
        """基础探测通过仍必须保留真实任务、版本和向量验收缺项。"""
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / "result.json"
            required = ["query_log", "query_trace_id_by_condition", "query_log_list_by_tracelog",
                        "query_service_release_history", "search_code", "read_code_file", "findServiceEntry",
                        "rag.search_knowledge"]

            def response(request, timeout):
                """返回健康和知识库元数据，并检查没有出现任务提交请求。"""
                self.assertNotIn("conversations", request.full_url)
                value = [{"knowledgeBaseId": "service-description", "documentCount": 48}] \
                    if request.full_url.endswith("knowledge-bases") else {"status": "UP"}
                return io.BytesIO(json.dumps(value).encode())

            with patch("check_runtime_ready.urllib.request.urlopen", side_effect=response), \
                    patch("check_runtime_ready.rpc", side_effect=[{"protocolVersion": "test"}, None,
                          {"tools": [{"name": name} for name in required]}]) as mcp, redirect_stdout(io.StringIO()):
                self.assertEqual(check_runtime_ready.check(self.arguments(output)), 0)
            result = json.loads(output.read_text())
            self.assertTrue(result["infrastructure_preflight_passed"])
            self.assertFalse(result["all_ready"])
            self.assertFalse(result["task_submitted"])
            self.assertEqual(result["real_model_calls"], 0)
            self.assertEqual([call.args[1] for call in mcp.call_args_list],
                             ["initialize", "notifications/initialized", "tools/list"])

    def test_unreachable_services_record_blockers_and_skip_dependent_calls(self):
        """健康失败时不继续做依赖探测，不把空响应当成功。"""
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / "result.json"
            with patch("check_runtime_ready.urllib.request.urlopen", side_effect=TimeoutError), \
                    patch("check_runtime_ready.rpc") as mcp, redirect_stdout(io.StringIO()):
                self.assertEqual(check_runtime_ready.check(self.arguments(output)), 1)
            result = json.loads(output.read_text())
            self.assertEqual(len(result["checks"]), 3)
            self.assertFalse(result["infrastructure_preflight_passed"])
            mcp.assert_not_called()

    def test_base_url_rejects_embedded_credentials(self):
        """基础地址不能携带会被验收日志或请求路径意外暴露的凭据。"""
        with self.assertRaises(argparse.ArgumentTypeError):
            check_runtime_ready.base_url("https://user:password@example.com")


if __name__ == "__main__":
    unittest.main()
