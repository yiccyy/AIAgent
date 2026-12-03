#!/usr/bin/env python3
"""利用已有 Boot JAR 与只读依赖缓存编译和验证，不写全局 Gradle 目录或下载依赖。"""

import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import uuid
import zipfile


ROOT = Path(__file__).resolve().parents[1]
CACHE = Path.home() / ".gradle/caches/modules-2/files-2.1"


def cached_jars():
    """每个缓存组件只选一个版本，排除源码包，Boot JAR 精确依赖另在前面优先使用。"""
    selected = {}
    for path in CACHE.rglob("*.jar"):
        if path.name.endswith(("-sources.jar", "-javadoc.jar")):
            continue
        group, artifact, version = path.relative_to(CACHE).parts[:3]
        key = (group, artifact)
        order = tuple(int(number) for number in re.findall(r"\d+", version))
        if key not in selected or order > selected[key][0]:
            selected[key] = (order, path)
    return [item[1] for item in selected.values()]


def compile_sources(javac, sources, output, classpath, processor):
    """编译当前源文件到独立目录，明确启用已有 Lombok，不改常规构建产物。"""
    output.mkdir(parents=True, exist_ok=True)
    arguments = [str(path) for base in sources
                 for path in ([base] if base.is_file() else sorted(base.rglob("*.java")))]
    result = subprocess.run([javac, "--release", "17", "-encoding", "UTF-8", "-parameters", "-cp", classpath,
                    "-processorpath", str(processor), "-processor",
                    "lombok.launch.AnnotationProcessorHider$AnnotationProcessor", "-d", str(output), *arguments],
                   cwd=ROOT)
    if result.returncode:
        raise SystemExit("Java 源码编译失败；编译器退出码 %d" % result.returncode)


def main():
    """先编译当前 MCP、准备程序和测试，再执行指定准备主类或测试启动器。"""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--module", choices=["mcp-server", "agent-service", "rag-service"], default="mcp-server")
    parser.add_argument("--main", default="com.aiagent.mcp.loadtest.RunJavaTests")
    parser.add_argument("--jvm-arg", action="append", default=[])
    parser.add_argument("--extra-classpath-file", type=Path, action="append", default=[])
    parser.add_argument("--extra-source", type=Path, action="append", default=[])
    parser.add_argument("--test-agent", action="store_true")
    parser.add_argument("arguments", nargs=argparse.REMAINDER)
    args = parser.parse_args()
    work = args.work.resolve()
    work.mkdir(parents=True, exist_ok=True)
    libraries = work / "libraries"
    libraries.mkdir(exist_ok=True)
    module = ROOT / "app" / args.module
    boot = module / "build/libs" / (args.module + "-0.1.0-SNAPSHOT.jar")
    with zipfile.ZipFile(boot) as jar:
        for item in jar.infolist():
            if item.filename.startswith("BOOT-INF/lib/") and item.filename.endswith(".jar"):
                target = libraries / Path(item.filename).name
                if not target.exists():
                    target.write_bytes(jar.read(item))
    cached = cached_jars()
    processor = next(path for path in cached if path.name.startswith("lombok-"))
    h2 = next(path for path in cached if path.name.startswith("h2-"))
    test_groups = {"org.junit", "org.junit.jupiter", "org.junit.platform", "org.assertj", "org.mockito",
                   "org.opentest4j", "org.apiguardian", "net.bytebuddy", "org.objenesis", "org.hamcrest"}
    tests = [path for path in cached if path.relative_to(CACHE).parts[0] in test_groups
             or path.name.startswith(("spring-test-", "spring-boot-test-", "spring-boot-test-autoconfigure-",
                                      "reactor-test-"))]
    for artifact, group, core in [("spring-test", "org.springframework", "spring-core"),
                                  ("spring-boot-test", "org.springframework.boot", "spring-boot"),
                                  ("spring-boot-test-autoconfigure", "org.springframework.boot", "spring-boot")]:
        version = next(libraries.glob(core + "-[0-9]*.jar")).stem[len(core) + 1:]
        matching = [p for p in (CACHE / group / artifact / version).rglob("*.jar")
                    if not p.name.endswith(("-sources.jar", "-javadoc.jar"))]
        if matching:
            tests = [p for p in tests if p.relative_to(CACHE).parts[:2] != (group, artifact)] + matching
    main_output = work / "classes"
    test_output = work / "test-classes"
    base = os.pathsep.join(str(path) for path in [*sorted(libraries.glob("*.jar")), h2, processor])
    if args.extra_classpath_file:
        base = os.pathsep.join([*(path.read_text().strip() for path in args.extra_classpath_file), base])
    classpath = os.pathsep.join([base, *(str(path) for path in tests)])
    compile_sources("javac", [module / "src/main/java"], main_output, classpath, processor)
    classpath = os.pathsep.join([str(main_output), str(module / "src/main/resources"), classpath])
    helpers = [ROOT / "loadtest/java"] if args.module == "mcp-server" else [
        ROOT / "loadtest/java/com/aiagent/mcp/loadtest/RunJavaTests.java"]
    if args.module == "rag-service":
        helpers.append(ROOT / "loadtest/rag-java")
    compile_sources("javac", [*helpers, *args.extra_source, module / "src/test/java"], test_output,
                    os.pathsep.join([classpath, *(str(path) for path in cached)]), processor)
    runtime = os.pathsep.join([str(test_output), str(module / "src/test/resources"), classpath])
    (work / "classpath.txt").write_text(runtime, encoding="utf-8")
    (work / "main-classpath.txt").write_text(os.pathsep.join([str(main_output),
        str(module / "src/main/resources"), base]), encoding="utf-8")
    java_args = args.arguments[1:] if args.arguments[:1] == ["--"] else args.arguments
    if not java_args and args.main == "com.aiagent.mcp.loadtest.RunJavaTests" and args.module != "mcp-server":
        java_args = ["--package", "com.aiagent.agent" if args.module == "agent-service" else "com.aiagent.rag.service"]
    agent = []
    if args.main == "com.aiagent.mcp.loadtest.RunJavaTests" or args.test_agent:
        # 显式预加载自有测试 JVM 的 agent，避免 Mockito 通过外部进程自附加。
        byte_buddy = next(path for path in cached if path.name.startswith("byte-buddy-agent-"))
        agent = ["-javaagent:" + str(byte_buddy)]
    log_directory = work / "runs"
    log_directory.mkdir(exist_ok=True)
    log_path = log_directory / (uuid.uuid4().hex + ".log")
    with log_path.open("w", encoding="utf-8") as log:
        result = subprocess.run(["java", "-Xmx1g", "-Dfile.encoding=UTF-8", *agent, *args.jvm_arg,
                                 "-cp", runtime, args.main, *java_args], cwd=ROOT, stdout=log, stderr=subprocess.STDOUT)
    output = log_path.read_text(encoding="utf-8")
    summary = re.search(r"Test run finished.*?(?=Failures \(|$)", output, re.S)
    print((summary.group() if summary else "\n".join(output.splitlines()[-12:]))[-4000:])
    print("execution_log", log_path)
    if result.returncode:
        print("\n".join(output.splitlines()[-60:]))
    (work / "execution.json").write_text(json.dumps({"module": args.module, "main": args.main, "arguments": java_args,
                                                     "exit_code": result.returncode, "gradle_check": False,
                                                     "execution_log": str(log_path),
                                                     "preloaded_test_agent": bool(agent)},
                                                    ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    raise SystemExit(result.returncode)


if __name__ == "__main__":
    main()
