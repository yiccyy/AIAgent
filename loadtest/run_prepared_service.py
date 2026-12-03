#!/usr/bin/env python3
"""在独立环境以前台方式运行一个已准备服务；不会停止、替换或接管已有进程。"""

import argparse
import json
import os
from pathlib import Path


def main():
    """使用隔离数据配置；真实模型凭据只接受调用方显式环境变量，不打印其内容。"""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--module", choices=["agent-service", "mcp-server", "rag-service"], required=True)
    parser.add_argument("--runtime-env", type=Path, required=True)
    parser.add_argument("--jar", type=Path, required=True)
    args = parser.parse_args()
    if not args.jar.is_file():
        parser.error("已准备的 JAR 不存在")
    environment = os.environ.copy()
    environment.update(json.loads(args.runtime_env.read_text()))
    for name in ("APP_LLM_API_KEY", "APP_LLM_PROVIDER", "APP_LLM_MODEL", "APP_LLM_BASE_URL", "APP_TITLE_MODEL_MODEL",
                 "APP_SILICON_FLOW_API_KEY", "SILICON_FLOW_API_KEY"):
        if os.environ.get(name):
            environment[name] = os.environ[name]
    if os.environ.get("SILICON_FLOW_API_KEY") and not os.environ.get("APP_SILICON_FLOW_API_KEY"):
        environment["APP_SILICON_FLOW_API_KEY"] = os.environ["SILICON_FLOW_API_KEY"]
    ports = {"agent-service": 18100, "mcp-server": 18101, "rag-service": 18201}
    if args.module != "mcp-server":
        environment.pop("APP_MOCK_LOG_ENABLED", None)
        environment.pop("APP_MOCK_LOG_DATABASE_PATH", None)
    command = ["java", "-Xmx1g", "-Dfile.encoding=UTF-8", "-jar", str(args.jar.resolve()),
               "--server.port=" + str(ports[args.module])]
    if args.module == "mcp-server":
        command.append("--app.tool-publication.exposed-groups=stable,source-code")
    os.execvpe("java", command, environment)


if __name__ == "__main__":
    main()
