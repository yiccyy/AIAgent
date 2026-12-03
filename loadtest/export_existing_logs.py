#!/usr/bin/env python3
"""只读导出现有 SQLite 日志，保留 epoch 时间和原始事实；不重建或修改原库。"""

import argparse
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import sqlite3


def export_logs(source, output):
    """1、打开只读事务；2、流式导出；3、记录密度与锚点；4、保留可复核来源摘要。"""
    if not source.is_file():
        raise ValueError("源 SQLite 数据库不存在")
    if output.exists():
        raise ValueError("输出目录已存在，拒绝覆盖")
    output.mkdir(parents=True)
    with sqlite3.connect(source.as_uri() + "?mode=ro", uri=True) as connection:
        connection.execute("PRAGMA query_only=ON")
        connection.execute("BEGIN")
        count, minimum, maximum = connection.execute(
            "SELECT COUNT(*), MIN(timestamp), MAX(timestamp) FROM logs").fetchone()
        if not count:
            raise ValueError("源日志数据库为空")
        density = connection.execute("SELECT COUNT(*), MIN(total), MAX(total) FROM "
                                     "(SELECT COUNT(*) AS total FROM logs GROUP BY timestamp / 60)").fetchone()
        metadata = dict(connection.execute("SELECT key, value FROM dataset_metadata"))
        digest = hashlib.sha256()
        with (output / "logs.jsonl").open("wb") as stream:
            for timestamp, payload in connection.execute("SELECT timestamp, payload FROM logs"):
                data = json.dumps({"epoch_seconds": timestamp, "log": json.loads(payload)},
                                  ensure_ascii=False, separators=(",", ":")).encode("utf-8") + b"\n"
                stream.write(data)
                digest.update(data)
        summary = {"exported_at": datetime.now(timezone.utc).isoformat(), "source": str(source),
                   "source_bytes": source.stat().st_size, "source_metadata": metadata,
                   "source_log_count": count, "minimum_epoch": minimum, "maximum_epoch": maximum,
                   "source_end_epoch": (maximum // 60 + 1) * 60,
                   "minute_buckets": density[0], "minimum_logs_per_minute": density[1],
                   "maximum_logs_per_minute": density[2], "logs_sha256": digest.hexdigest(),
                   "source_read_only": True}
    (output / "export.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(summary, ensure_ascii=False))


def main():
    """解析显式输入输出路径，避免默认操作用户原始数据目录。"""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    export_logs(args.source.resolve(), args.output.resolve())


if __name__ == "__main__":
    main()
