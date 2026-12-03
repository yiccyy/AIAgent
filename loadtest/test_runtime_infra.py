"""验证准备环境隔离、凭据输出和启动参数，测试本身不启动服务。"""

from contextlib import redirect_stdout
import io
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

import prepare_runtime_infra
import run_prepared_service


class RuntimeInfrastructureTests(unittest.TestCase):
    """只检查生成物和自有启动器参数，避免接管已有服务或数据源。"""

    def test_infrastructure_is_isolated_and_does_not_print_credentials(self):
        """独立项目、端口和卷不可指向已有观测环境，输出不能包含凭据值。"""
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / "infra"
            captured = io.StringIO()
            with redirect_stdout(captured):
                prepare_runtime_infra.prepare(output)
            compose = json.loads((output / "compose.json").read_text())
            environment = json.loads((output / "runtime-env.json").read_text())
            self.assertEqual(compose["services"]["mysql"]["ports"], ["127.0.0.1:33306:3306"])
            self.assertFalse(any(value.get("external") for value in compose["volumes"].values()))
            self.assertEqual(output.stat().st_mode & 0o777, 0o700)
            self.assertNotIn(environment["SPRING_DATASOURCE_PASSWORD"], captured.getvalue())
            self.assertNotIn(environment["SPRING_DATA_REDIS_PASSWORD"], captured.getvalue())
            self.assertEqual(environment["APP_LLM_API_KEY"], "preparation-unconfigured")
            with self.assertRaises(ValueError):
                prepare_runtime_infra.prepare(output)

    def test_launcher_pins_isolated_dependencies_and_preserves_explicit_model_key(self):
        """应用启动器必须覆盖旧数据源，且不得将模型凭据写入进程参数。"""
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / "infra"
            with redirect_stdout(io.StringIO()):
                prepare_runtime_infra.prepare(output)
            jar = Path(directory) / "mcp.jar"
            jar.write_bytes(b"fixture")
            argv = ["run_prepared_service.py", "--module", "mcp-server", "--runtime-env",
                    str(output / "runtime-env.json"), "--jar", str(jar)]
            with patch.object(sys, "argv", argv), \
                    patch.dict(os.environ, {"SPRING_DATASOURCE_URL": "jdbc:mysql://old-database/original",
                                            "APP_LLM_API_KEY": "explicit-test-key"}), \
                    patch("run_prepared_service.os.execvpe") as execute:
                run_prepared_service.main()
            executable, command, environment = execute.call_args.args
            self.assertEqual(executable, "java")
            self.assertIn(":33306/aiagent_prepare", environment["SPRING_DATASOURCE_URL"])
            self.assertEqual(environment["APP_LLM_API_KEY"], "explicit-test-key")
            self.assertNotIn("explicit-test-key", " ".join(command))
            self.assertIn("--server.port=18101", command)
            self.assertIn("--app.tool-publication.exposed-groups=stable,source-code", command)


if __name__ == "__main__":
    unittest.main()
