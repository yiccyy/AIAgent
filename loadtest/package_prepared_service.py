#!/usr/bin/env python3
"""从当前编译类和已缓存精确依赖生成独立可运行 JAR，记录来源；不冒充 Gradle 构建。"""

import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import zipfile


ROOT = Path(__file__).resolve().parents[1]


def digest(path):
    """流式记录输入与产物摘要，避免大文件一次性进入内存。"""
    result = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            result.update(block)
    return result.hexdigest()


def package(module, work, target):
    """1、核对独立输出；2、编译共享组件；3、替换当前类及资源；4、检查压缩布局与启动器。"""
    if target.exists() or target.with_suffix(".build.json").exists():
        raise ValueError("目标产物或记录已存在，拒绝覆盖")
    source = ROOT / "app" / module
    base = source / "build/libs" / (module + "-0.1.0-SNAPSHOT.jar")
    classes = work / "classes"
    classpath = (work / "main-classpath.txt").read_text().strip()
    shared = target.parent / (target.stem + "-shared-classes")
    shared.mkdir(parents=True, exist_ok=False)
    result = subprocess.run(["javac", "--release", "17", "-encoding", "UTF-8", "-parameters", "-cp", classpath,
                             "-d", str(shared), *(str(p) for p in
                             (ROOT / "lib/observability/src/main/java").rglob("*.java"))], cwd=ROOT)
    if result.returncode:
        raise ValueError("共享组件编译失败")
    overlay = {}
    for directory in [classes, shared, source / "src/main/resources", ROOT / "lib/observability/src/main/resources"]:
        for path in directory.rglob("*"):
            if path.is_file():
                name = "BOOT-INF/classes/" + path.relative_to(directory).as_posix()
                if name in overlay and overlay[name].read_bytes() != path.read_bytes():
                    raise ValueError("类或资源重复且内容不同: " + name)
                overlay[name] = path
    if not any(name.endswith("Application.class") for name in overlay):
        raise ValueError("没有发现已编译的应用入口")
    extra_library = None
    if module == "mcp-server":
        candidates = [Path(part) for part in classpath.split(":") if Path(part).name.startswith("h2-")]
        extra_library = next(path for path in candidates if path.is_file())
    with zipfile.ZipFile(base) as original:
        names = original.namelist()
        if len(set(names)) != len(names) or any(name.upper().endswith((".SF", ".RSA", ".DSA"))
                                               for name in names if name.upper().startswith("META-INF/")):
            raise ValueError("原始 JAR 有重复条目或签名，拒绝派生")
        index = original.read("BOOT-INF/classpath.idx").decode("utf-8")
        extra_name = "BOOT-INF/lib/" + extra_library.name if extra_library else None
        if extra_name and extra_name not in names:
            index = index.rstrip() + '\n- "' + extra_name + '"\n'
        with zipfile.ZipFile(target, "x") as output:
            for item in original.infolist():
                if not item.filename.startswith("BOOT-INF/classes/") and item.filename != "BOOT-INF/classpath.idx":
                    output.writestr(item, original.read(item.filename))
            for name, path in sorted(overlay.items()):
                output.write(path, name, compress_type=zipfile.ZIP_DEFLATED)
            output.writestr("BOOT-INF/classpath.idx", index)
            if extra_name and extra_name not in names:
                output.writestr(extra_name, extra_library.read_bytes(), compress_type=zipfile.ZIP_STORED)
    with zipfile.ZipFile(target) as jar:
        if len(jar.namelist()) != len(set(jar.namelist())):
            raise ValueError("派生产物含重复条目")
        for name, path in overlay.items():
            if jar.read(name) != path.read_bytes():
                raise ValueError("类或资源未按当前版本打包: " + name)
        for item in jar.infolist():
            if item.filename.startswith("BOOT-INF/lib/") and item.filename.endswith(".jar"):
                if item.compress_type != zipfile.ZIP_STORED:
                    raise ValueError("嵌套依赖 JAR 不能再次压缩: " + item.filename)
    checked = subprocess.run(["java", "-Djarmode=tools", "-jar", str(target), "--help"], cwd=ROOT,
                              text=True, capture_output=True, timeout=30)
    report = {"module": module, "build_type": "jdk_compiled_boot_layout", "gradle_build_verified": False,
              "base_jar_sha256": digest(base), "target_jar_sha256": digest(target), "classes_and_resources": len(overlay),
              "current_entries_verified": True, "nested_jar_layout_verified": True,
              "boot_tools_exit_code": checked.returncode, "boot_launcher_verified": checked.returncode == 0,
              "service_network_verified": False,
              "source_sha256": {str(p.relative_to(ROOT)): digest(p)
                                for directory in [source / "src/main", ROOT / "lib/observability/src/main"]
                                for p in sorted(directory.rglob("*")) if p.is_file()}}
    target.with_suffix(".build.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({key: value for key, value in report.items() if key != "source_sha256"}, ensure_ascii=False))
    if checked.returncode:
        raise ValueError("Boot 启动器检查失败: " + checked.stderr[-1000:])


def main():
    """显式指定已编译模块和新产物路径，不启动业务服务或改写原 JAR。"""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--module", choices=["mcp-server", "agent-service", "rag-service"], required=True)
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--target", type=Path, required=True)
    args = parser.parse_args()
    args.target.resolve().parent.mkdir(parents=True, exist_ok=True)
    package(args.module, args.work.resolve(), args.target.resolve())


if __name__ == "__main__":
    main()
