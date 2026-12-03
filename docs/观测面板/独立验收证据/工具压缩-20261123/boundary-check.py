"""边界验收独立复算接口，不以固定文案代替业务事实。"""
from pathlib import Path
from contextlib import redirect_stdout
from urllib.parse import urlencode
import io
import json
import runpy

BASE = Path(__file__).resolve().parent
with redirect_stdout(io.StringIO()):
    helpers = runpy.run_path(str(BASE / 'api-check.py'))
request, save = helpers['request'], helpers['save']
fixture = json.loads((BASE / 'boundary-fixtures.json').read_text())
result = {}
for name, identity in fixture['tasks'].items():
    if name.endswith('Node'):
        continue
    status, summary = request('/tasks/' + identity + '/summary')
    assert status == 200
    save('boundary-' + name + '-summary.json', summary)
    result[name] = {'toolSummary': summary['toolSummary'], 'compression': summary['compression']}
assert result['allNotExecuted']['toolSummary']['executionSuccessRate']['value'] is None
assert result['allNotExecuted']['toolSummary']['executionSuccessRate']['denominator'] == 0
assert result['missingStart']['toolSummary']['executionSuccessRate']['value'] is None
assert result['missingStart']['toolSummary']['executionSuccessRate']['missingCount'] == 2
assert result['missingStart']['toolSummary']['executionSuccessRate']['state'] == 'PARTIAL'
assert result['lostTerminal']['compression']['activeCount'] == 0
assert result['lostTerminal']['compression']['missingCount'] == 1
assert result['overlap']['compression']['totalDurationMs'] == 16000
assert result['overlap']['compression']['durationRatio']['value'] is None
assert result['zero']['compression']['durationRatio']['value'] is None
assert result['long']['compression']['totalDurationMs'] == 1500
assert result['long']['compression']['durationRatio']['value'] == 0.15
status, focused = request('/tasks/' + fixture['tasks']['long'] + '/timeline?'
                          + urlencode({'size': 50, 'focusId': fixture['tasks']['longNode']}))
save('boundary-long-focused.json', focused)
assert status == 200 and focused['focusedNode']['id'] == fixture['tasks']['longNode']
assert not any(node['id'] == fixture['tasks']['longNode'] for node in focused['items'])
nodes = list(focused['items'])
cursor = focused['nextCursor']
while cursor:
    status, data = request('/tasks/' + fixture['tasks']['long'] + '/timeline?'
                           + urlencode({'size': 50, 'focusId': fixture['tasks']['longNode'], 'cursor': cursor}))
    assert status == 200
    nodes.extend(data['items'])
    cursor = data['nextCursor']
assert len(nodes) == len(set(node['id'] for node in nodes)) == 59
result['longPaging'] = {'count': len(nodes), 'focusedOutsideFirstPage': True}
status, page = request('/tasks?' + urlencode({**fixture['window'], 'source': 'TOOL',
    'executionOnly': 'true', 'timeField': 'COMPLETED_AT', 'size': 1}))
assert status == 200 and page['items'][0]['id'] == fixture['tasks']['crossWindow']
result['crossWindowIds'] = [row['id'] for row in page['items']]
save('boundary-execution-tasks.json', page)
status, page = request('/tasks?' + urlencode({**fixture['window'], 'size': 1}))
cursor = page['nextCursor']
status, bad = request('/tasks?' + urlencode({**fixture['window'], 'size': 1, 'source': 'TOOL',
    'executionOnly': 'true', 'cursor': cursor}))
assert status == 400
result['changedCursorStatus'] = status
status, _ = request('/session', {'username': 'observer', 'password': (
    helpers['ROOT'] / '.local/observability/admin-password').read_text().strip()})
assert status == 200
status, data = request('/tasks/' + fixture['tasks']['long'] + '/summary')
assert status == 404
result['otherTenantStatus'] = status
save('boundary-result.json', result)
print(json.dumps(result, ensure_ascii=False, indent=2))
