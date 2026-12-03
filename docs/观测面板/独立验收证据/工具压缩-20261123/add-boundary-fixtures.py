"""独立补充隔离边界样本；仅写受控租户，不实际调用模型或工具。"""
from pathlib import Path
from datetime import datetime, timezone, timedelta
import json
import uuid
import hashlib
import subprocess

ROOT = Path('/Users/cy/Documents/AI/AIAgent')
OUT = Path(__file__).resolve().parent
TENANT = 'core-acceptance-20261119'
START = datetime(2026, 11, 22, 10, tzinfo=timezone.utc)
sql = []
samples = {}


def insert(table, fields):
    """数据仅由本脚本固定字段产生，统一转义并保持空值。"""
    def value(item):
        if item is None:
            return 'NULL'
        if isinstance(item, (int, float)):
            return str(item)
        if isinstance(item, datetime):
            item = item.strftime('%Y-%m-%d %H:%M:%S.%f')
        return "'" + str(item).replace('\\', '\\\\').replace("'", "''") + "'"
    sql.append('INSERT INTO ' + table + '(' + ','.join(fields) + ') VALUES('
               + ','.join(value(item) for item in fields.values()) + ');')


def at(ms):
    """绝对时间来自本次受控样本的显式输入。"""
    return None if ms is None else START + timedelta(milliseconds=ms)


def task(name, rounds=1, end=10000):
    """样本明确命名为独立验收受控记录，与真实任务分开。"""
    identity = str(uuid.uuid4())
    insert('conversation', {'id': identity, 'tenant_id': TENANT, 'user_id': 'independent-review',
           'title': '独立验收受控样本：' + name, 'status': 'ACTIVE', 'created_at': START, 'updated_at': START})
    insert('agent_task', {'id': identity, 'conversation_id': identity, 'tenant_id': TENANT,
           'user_id': 'independent-review', 'user_message_id': 1, 'assistant_message_id': 2,
           'status': 'COMPLETED', 'model_request_count': rounds,
           'system_prompt_hash': hashlib.sha256(name.encode()).hexdigest(),
           'system_prompt_content': '受控元数据，不代表真实执行', 'heartbeat_deadline_at': at(end),
           'started_at': START, 'completed_at': at(end), 'updated_at': at(end), 'mode_snapshot': 'PROBLEM'})
    samples[name] = identity
    return identity


def stage(identity, round_no, status, begin=None, end=None, duration=None):
    """阶段使用独立稳定标识，端点允许显式不完整。"""
    node = str(uuid.uuid4())
    insert('task_stage_observation', {'tenant_id': TENANT, 'task_id': identity, 'node_id': node,
           'stage_type': 'CONTEXT_COMPRESS', 'status': status, 'model_round': round_no,
           'started_at': at(begin), 'completed_at': at(end), 'duration_ms': duration,
           'created_at': at(begin or 0), 'updated_at': at(end or begin or 0)})
    return 'stage:' + node


def tool(identity, index, status, begin=None):
    """完成时间落在窗口内，开始时间可早于窗口或缺失。"""
    insert('tool_execution', {'task_id': identity, 'tool_call_id': str(uuid.uuid4()),
           'idempotency_key': hashlib.sha256((identity + str(index)).encode()).hexdigest(),
           'tool_name': 'independent_boundary_tool', 'status': status, 'attempts': 0 if begin is None else 1,
           'started_at': at(begin), 'completed_at': at(500 + index), 'created_at': START, 'updated_at': at(600)})


identity = task('allNotExecuted')
tool(identity, 1, 'REJECTED')
tool(identity, 2, 'CANCELLED')
identity = task('missingStart')
tool(identity, 1, 'SUCCEEDED')
tool(identity, 2, 'UNKNOWN')
identity = task('lostTerminal')
stage(identity, 1, 'RUNNING', 1000)
identity = task('overlap', 2)
stage(identity, 1, 'SUCCEEDED', 0, 8000, 8000)
stage(identity, 2, 'SUCCEEDED', 2000, 10000, 8000)
identity = task('zero', 1, 0)
stage(identity, 1, 'SUCCEEDED', 0, 0, 0)
identity = task('long', 55)
for round_no in range(1, 56):
    insert('model_call_observation', {'call_id': str(uuid.uuid4()), 'tenant_id': TENANT, 'task_id': identity,
           'purpose': 'MAIN_LOOP', 'model_round': round_no, 'status': 'SUCCEEDED', 'usage_source': 'UNAVAILABLE',
           'duration_ms': 50, 'started_at': at(round_no * 100), 'completed_at': at(round_no * 100 + 50),
           'updated_at': at(round_no * 100 + 50)})
    if round_no < 55:
        stage(identity, round_no, 'NOT_APPLICABLE')
samples['longNode'] = stage(identity, 55, 'SUCCEEDED', 8000, 9500, 1500)
insert('model_call_observation', {'call_id': str(uuid.uuid4()), 'tenant_id': TENANT, 'task_id': identity,
       'purpose': 'CONTEXT_SUMMARY', 'status': 'SUCCEEDED', 'usage_source': 'UNAVAILABLE',
       'duration_ms': 1000, 'started_at': at(8200), 'completed_at': at(9200), 'updated_at': at(9200)})
identity = task('crossWindow')
tool(identity, 1, 'SUCCEEDED', -1000)
command = ['docker', 'compose', '-f', 'compose.observability.yml', 'exec', '-T', 'mysql', 'mysql',
           '--defaults-extra-file=/run/secrets/mysql_client', '-h127.0.0.1', '-Daiagent']
subprocess.run(command, input='START TRANSACTION;\n' + '\n'.join(sql) + '\nCOMMIT;',
               text=True, capture_output=True, check=True, cwd=ROOT)
(OUT / 'boundary-fixtures.json').write_text(json.dumps({'tenant': TENANT, 'tasks': samples,
    'window': {'from': START.isoformat(), 'to': (START + timedelta(hours=1)).isoformat()},
    'note': '独立构建的受控元数据，不代表真实执行'}, ensure_ascii=False, indent=2))
print('已建立7个隔离边界任务，未调用或重放工具')
