#!/usr/bin/env python3
"""生成独立的准备环境配置和凭据；不启动 Docker、服务或压测。"""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import secrets


ROOT = Path(__file__).resolve().parents[1]


def prepare(output):
    """1、复用已固定镜像；2、生成隔离凭据；3、声明新端口/卷；4、输出应用环境。"""
    if output.exists():
        raise ValueError("准备环境目录已存在，拒绝覆盖")
    output.mkdir(parents=True, mode=0o700)
    os.chmod(output, 0o700)
    pinned = re.findall(r'(?:image:\s+|^\s+)(\S+@sha256:[a-f0-9]{64})',
                        (ROOT / "compose.observability.yml").read_text(), re.M)
    images = {name: next(image for image in pinned if image.startswith(prefix)) for name, prefix in
              [("mysql", "mysql:"), ("redis", "redis:"), ("elasticsearch", "docker.elastic.co/elasticsearch/")]}
    passwords = {name: secrets.token_hex(24) for name in ("database_password", "database_root_password", "redis_password")}
    for name, value in passwords.items():
        path = output / name
        path.write_text(value + "\n")
        # Docker 非 root 进程需要读取绑定文件，宿主访问由上级私有目录 0700 保护。
        os.chmod(path, 0o444)
    redis_conf = output / "redis.conf"
    redis_conf.write_text("bind 0.0.0.0\nprotected-mode yes\nappendonly yes\nrequirepass "
                          + passwords["redis_password"] + "\n")
    os.chmod(redis_conf, 0o444)
    compose = {
        "name": "aiagent-preparation-" + hashlib.sha256(str(output).encode()).hexdigest()[:8],
        "services": {
            "mysql": {"image": images["mysql"], "environment": {
                "MYSQL_DATABASE": "aiagent_prepare", "MYSQL_USER": "aiagent_prepare",
                "MYSQL_PASSWORD_FILE": "/run/secrets/database_password",
                "MYSQL_ROOT_PASSWORD_FILE": "/run/secrets/database_root_password"},
                "command": ["--character-set-server=utf8mb4", "--collation-server=utf8mb4_0900_ai_ci",
                            "--default-time-zone=+00:00"],
                "ports": ["127.0.0.1:33306:3306"],
                "volumes": ["mysql-data:/var/lib/mysql",
                    str(ROOT / "app/agent-service/src/main/resources/db/agent-service-schema.sql")
                    + ":/docker-entrypoint-initdb.d/10-agent.sql:ro",
                    str(ROOT / "app/mcp-server/src/main/resources/schema.sql")
                    + ":/docker-entrypoint-initdb.d/20-mcp.sql:ro"],
                "secrets": ["database_password", "database_root_password"],
                "healthcheck": {"test": ["CMD-SHELL", "mysqladmin ping -h 127.0.0.1 --silent"],
                                "interval": "5s", "timeout": "3s", "retries": 30}},
            "redis": {"image": images["redis"], "command": ["redis-server", "/usr/local/etc/redis/redis.conf"],
                "ports": ["127.0.0.1:36379:6379"], "volumes": ["redis-data:/data",
                    str(redis_conf) + ":/usr/local/etc/redis/redis.conf:ro"], "secrets": ["redis_password"],
                "healthcheck": {"test": ["CMD-SHELL",
                    "REDISCLI_AUTH=$$(cat /run/secrets/redis_password) redis-cli ping | grep -q PONG"],
                    "interval": "5s", "timeout": "3s", "retries": 30}},
            "elasticsearch": {"image": images["elasticsearch"], "environment": {
                "discovery.type": "single-node", "xpack.security.enabled": "false", "ES_JAVA_OPTS": "-Xms512m -Xmx512m"},
                "ports": ["127.0.0.1:39200:9200"], "volumes": ["elasticsearch-data:/usr/share/elasticsearch/data"],
                "healthcheck": {"test": ["CMD-SHELL", "curl -fsS http://localhost:9200/_cluster/health"],
                                "interval": "5s", "timeout": "3s", "retries": 30}}},
        "volumes": {"mysql-data": {}, "redis-data": {}, "elasticsearch-data": {}},
        "secrets": {name: {"file": str(output / name)} for name in passwords}}
    (output / "compose.json").write_text(json.dumps(compose, ensure_ascii=False, indent=2) + "\n")
    environment = {
        "SERVER_ADDRESS": "127.0.0.1",
        "SPRING_DATASOURCE_URL": "jdbc:mysql://127.0.0.1:33306/aiagent_prepare?connectionTimeZone=UTC",
        "SPRING_DATASOURCE_USERNAME": "aiagent_prepare", "SPRING_DATASOURCE_PASSWORD": passwords["database_password"],
        "SPRING_DATA_REDIS_HOST": "127.0.0.1", "SPRING_DATA_REDIS_PORT": "36379",
        "SPRING_DATA_REDIS_PASSWORD": passwords["redis_password"],
        "APP_ELASTICSEARCH_BASE_URL": "http://127.0.0.1:39200",
        "APP_ELASTICSEARCH_INDEX_NAME": "preparation-knowledge-chunk-v1",
        "APP_ELASTICSEARCH_DOCUMENT_INDEX_NAME": "preparation-knowledge-document-v1",
        "APP_RAG_CLIENT_BASE_URL": "http://127.0.0.1:18201",
        "SPRING_AI_MCP_CLIENT_STREAMABLE_HTTP_CONNECTIONS_TROUBLESHOOTING_TOOLS_URL": "http://127.0.0.1:18101",
        "SPRING_AI_MCP_CLIENT_STREAMABLE_HTTP_CONNECTIONS_TROUBLESHOOTING_TOOLS_ENDPOINT": "/api/mcp",
        "APP_DEVOPS_CLIENT_MOCK_ENABLED": "true", "APP_CODE_READ_MOCK_ENABLED": "true",
        "APP_MOCK_LOG_ENABLED": "true", "APP_MOCK_LOG_DATABASE_PATH": str(ROOT / ".local/loadtest/indexed-logs-v1/logs"),
        "APP_LLM_API_KEY": "preparation-unconfigured", "APP_SILICON_FLOW_API_KEY": "preparation-unconfigured",
        "SILICON_FLOW_API_KEY": "preparation-unconfigured", "APP_SANDBOX_CLIENT_AUTH_TOKEN": "preparation-disabled",
        "APP_EVALUATION_ENABLED": "true"}
    private = output / "runtime-env.json"
    private.write_text(json.dumps(environment, indent=2) + "\n")
    os.chmod(private, 0o600)
    report = {"prepared": True, "services_started": False, "load_test_started": False,
              "project": compose["name"], "compose_file": str(output / "compose.json"),
              "infrastructure_ports": {"mysql": 33306, "redis": 36379, "elasticsearch": 39200},
              "application_ports": {"agent-service": 18100, "mcp-server": 18101, "rag-service": 18201},
              "real_model_credentials_configured": False, "images": images}
    (output / "preparation.json").write_text(json.dumps(report, indent=2) + "\n")
    print(json.dumps(report, ensure_ascii=False))


def main():
    """输出目录必须显式指定；凭据只保存在独立目录，不打印到控制台。"""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    prepare(args.output.resolve())


if __name__ == "__main__":
    main()
