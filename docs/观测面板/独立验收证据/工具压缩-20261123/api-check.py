"""独立验收：只读调用管理接口，私密凭据仅保留在内存。"""
import json
import urllib.request
import urllib.error
import http.cookiejar
from pathlib import Path
from urllib.parse import urlencode

BASE = Path(__file__).resolve().parent
ROOT = Path('/Users/cy/Documents/AI/AIAgent')
fixture = json.loads((ROOT / '.local/observability/tool-compression-20261123/fixtures.json').read_text())
client = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()))
origin = 'http://127.0.0.1:5173/api/agent/management/observability'


def request(path, data=None):
    """仅保存响应业务数据；不输出请求头、Cookie或凭据。"""
    body = None if data is None else json.dumps(data).encode()
    req = urllib.request.Request(origin + path, data=body, headers={'Content-Type': 'application/json',
                                                                 'Origin': 'http://127.0.0.1:5173'})
    try:
        with client.open(req, timeout=25) as response:
            return response.status, json.load(response)
    except urllib.error.HTTPError as error:
        return error.code, json.load(error)


def save(name, data):
    """证据仅记录接口白名单投影。"""
    (BASE / name).write_text(json.dumps(data, ensure_ascii=False, indent=2))


password = (ROOT / '.local/observability/core-acceptance/controlled-admin-password').read_text().strip()
code, _ = request('/session', {'username': 'core-acceptance', 'password': password})
assert code == 200, code
del password
query = fixture['window']
code, overview = request('/overview?' + urlencode(query))
assert code == 200
save('overview.json', overview)
result = {'toolRate': overview['metrics']['toolExecutionSuccessRate'], 'summaries': {}, 'filters': {}}
for name, task_id in fixture['tasks'].items():
    if name.endswith('FirstNode'):
        continue
    code, summary = request('/tasks/' + task_id + '/summary')
    assert code == 200, (name, code)
    save(name + '-summary.json', summary)
    result['summaries'][name] = {'toolSummary': summary['toolSummary'], 'compression': summary['compression']}
    code, timeline = request('/tasks/' + task_id + '/timeline?size=100')
    assert code == 200
    save(name + '-timeline.json', timeline)
for name, values in {
    'execution': {'source': 'TOOL', 'executionOnly': 'true', 'timeField': 'COMPLETED_AT'},
    'toolName': {'source': 'TOOL', 'executionOnly': 'true', 'timeField': 'COMPLETED_AT',
                'toolName': 'controlled_tool'},
    'success': {'source': 'TOOL', 'executionOnly': 'true', 'timeField': 'COMPLETED_AT',
               'sourceStatus': 'SUCCEEDED'},
    'invalidBool': {'source': 'TOOL', 'executionOnly': 'yes'},
    'invalidSource': {'source': 'MODEL', 'executionOnly': 'true'},
}.items():
    code, data = request('/tasks?' + urlencode({**query, **values}))
    save(name + '-tasks.json', data)
    result['filters'][name] = {'status': code, 'ids': [row['id'] for row in data.get('items', [])]}
code, focused = request('/tasks/' + fixture['tasks']['complete'] + '/timeline?'
                        + urlencode({'size': 1, 'focusId': fixture['tasks']['completeFirstNode']}))
assert code == 200
save('complete-focused.json', focused)
result['focused'] = focused['focusedNode']['id']
save('api-result.json', result)
print(json.dumps(result, ensure_ascii=False, indent=2))
