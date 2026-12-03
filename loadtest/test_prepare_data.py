"""离线验证数据可关联、边界精确、产物隔离以及 JAR 打包不会改业务代码。"""

from contextlib import redirect_stdout
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import prepare_data


class PreparationTests(unittest.TestCase):
    """用独立临时目录验证数据与产物契约，不连接应用或外部依赖。"""

    def setUp(self):
        """准备有界的小数据集，保留真实根因资源以校验跨文件关系。"""
        self.temporary = tempfile.TemporaryDirectory()
        self.root = Path(self.temporary.name)
        self.data = self.root / "data"
        with redirect_stdout(io.StringIO()):
            prepare_data.prepare(self.data, 2, 24, 2, 200)

    def tearDown(self):
        """只清理本用例创建的临时目录。"""
        self.temporary.cleanup()

    def test_trace_evidence_follows_preview_and_byte_boundaries_are_exact(self):
        """证据出现在预览预算后，且生成输入和代码版本仍能对应到真实资源。"""
        logs = prepare_data.read_json(self.data / "mcp-resources/mock" / prepare_data.SCENARIO)
        trace = [row for row in logs if row.get("traceId") == "loadtest-code-000000"]
        self.assertEqual(len(trace), 24)
        content = json.dumps(trace, ensure_ascii=False)
        self.assertGreater(content.index("episodes=0"), 4096)
        self.assertIn("baseline view assembler failed after release", content)
        resources = self.data / "mcp-resources"
        manifest = prepare_data.read_json(resources / "mock/code_repository_snapshots.json")
        version = manifest[prepare_data.APP_ID]["versions"][0]
        self.assertEqual(version["commitId"], prepare_data.COMMIT)
        assembler = next(item for item in version["files"] if item["path"].endswith("ViewResponseAssembler.java"))
        self.assertEqual((resources / assembler["resource"]).read_bytes(),
                         (prepare_data.ROOT / "app/mcp-server/src/main/resources" / assembler["resource"]).read_bytes())
        for size in (4096, 65536, 262144, 983040, 1048576, 1048577):
            payload = self.data / "tool-payloads" / ("result-%d.json" % size)
            self.assertEqual(payload.stat().st_size, size)
            self.assertEqual(prepare_data.read_json(payload)["status"], "SUCCESS")
        cases = prepare_data.read_json(self.data / "agent-cases.json")["cases"]
        self.assertFalse(any(case.get("requires_generated_mcp_data") for case in cases))
        self.assertEqual(len(cases), 9)
        manifest = prepare_data.read_json(self.data / "manifest.json")
        self.assertIn("loadtest/java/com/aiagent/mcp/loadtest/RunJavaTests.java", manifest["input_sha256"])
        self.assertIn("app/mcp-server/build.gradle", manifest["input_sha256"])
        self.assertIn("compose.observability.yml", manifest["input_sha256"])
        self.assertIn("lib/observability/src/main/java/com/aiagent/observability/MetricsAccessConfiguration.java",
                      manifest["input_sha256"])

    def test_validation_rejects_tampering_and_preparation_rejects_overwrite(self):
        """已生成批次不能被覆盖或在修改数据后继续冒充同一摘要。"""
        with self.assertRaisesRegex(ValueError, "拒绝覆盖"):
            prepare_data.prepare(self.data, 2, 24, 2, 200)
        payload = self.data / "tool-payloads/result-4096.json"
        payload.write_bytes(b"{}")
        with self.assertRaisesRegex(ValueError, "摘要不一致"):
            prepare_data.validate(self.data)

    def test_packaging_keeps_classes_source_and_zip_entries_unchanged(self):
        """派生物必须保持原类文件和源 JAR，ZIP 条目不能因覆盖资源而重复。"""
        source = self.root / "source.jar"
        with zipfile.ZipFile(source, "w") as jar:
            jar.writestr("BOOT-INF/classes/mock/code_repository_snapshots.json", b"{}")
            jar.writestr("BOOT-INF/classes/com/example/Main.class", b"immutable-class")
            jar.writestr("BOOT-INF/lib/framework.jar", b"immutable-dependency")
        digest = prepare_data.sha256(source)
        target = self.root / "loadtest.jar"
        with redirect_stdout(io.StringIO()):
            prepare_data.package_mcp(self.data, source, target)
        self.assertEqual(digest, prepare_data.sha256(source))
        with zipfile.ZipFile(target) as jar:
            self.assertEqual(len(jar.namelist()), len(set(jar.namelist())))
            self.assertEqual(jar.read("BOOT-INF/classes/com/example/Main.class"), b"immutable-class")
            self.assertEqual(jar.read("BOOT-INF/lib/framework.jar"), b"immutable-dependency")
            self.assertIn("BOOT-INF/classes/mock/source-code/loadtest/LoadFixture0000.java", jar.namelist())
        with redirect_stdout(io.StringIO()), self.assertRaisesRegex(ValueError, "拒绝覆盖"):
            prepare_data.package_mcp(self.data, source, target)

    def test_packaging_rejects_signed_input_before_creating_output(self):
        """带签名的 JAR 不能经过资源替换后被当作原来的已签名产物。"""
        source = self.root / "signed.jar"
        with zipfile.ZipFile(source, "w") as jar:
            jar.writestr("BOOT-INF/classes/mock/code_repository_snapshots.json", b"{}")
            jar.writestr("META-INF/APP.SF", b"signature")
        target = self.root / "output.jar"
        with redirect_stdout(io.StringIO()), self.assertRaisesRegex(ValueError, "已签名"):
            prepare_data.package_mcp(self.data, source, target)
        self.assertFalse(target.exists())

    def test_source_check_rejects_a_stale_batch(self):
        """源文件校验不能把旧批次绑定到已经改变的工作区。"""
        path = self.data / "manifest.json"
        manifest = prepare_data.read_json(path)
        manifest["input_sha256"]["loadtest/workloads.json"] = "0" * 64
        prepare_data.write_json(path, manifest)
        with self.assertRaisesRegex(ValueError, "源文件已变化"):
            prepare_data.validate(self.data, check_source=True)

    def test_source_check_rejects_added_input_files(self):
        """新增输入不能因为旧清单未收录而漏过版本验收。"""
        files = prepare_data.preparation_input_files() + [prepare_data.ROOT / "loadtest/new-helper.py"]
        with patch("prepare_data.preparation_input_files", return_value=files):
            with self.assertRaisesRegex(ValueError, "源文件集合"):
                prepare_data.validate(self.data, check_source=True)


if __name__ == "__main__":
    unittest.main()
