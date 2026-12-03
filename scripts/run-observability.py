#!/usr/bin/env python3
"""本机观测环境：专用数据卷、受限凭据、显式结构准备与可恢复的服务进程。"""
import argparse
import json
import os
import secrets
import hashlib
import shutil
from pathlib import Path
import signal
import subprocess
import time
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
PRIVATE = ROOT / '.local' / 'observability'
FRONTEND = ROOT.parent / 'AIAgentWeb'
SERVICES = ['agent-service', 'mcp-server', 'rag-service', 'rag-manager', 'sandbox-service']
PORTS = {'agent-service': 8000, 'mcp-server': 8100, 'rag-service': 8201, 'rag-manager': 8200, 'sandbox-service': 8300, 'frontend': 5173}


def prepare_secrets():
    """首次生成独立凭据，重跑保留原值；私密目录外只放没有密码的模板。"""
    PRIVATE.mkdir(parents=True, exist_ok=True, mode=0o700)
    PRIVATE.chmod(0o700)
    for name in ['mysql-password', 'mysql-root-password', 'redis-password', 'admin-password',
                 'cursor-key', 'prometheus-password', 'grafana-password', 'sandbox-token']:
        file = PRIVATE / name
        if not file.exists():
            file.write_text(secrets.token_urlsafe(36) + '\n')
        file.chmod(0o600)
    mysql = (PRIVATE / 'mysql-password').read_text().strip()
    (PRIVATE / 'mysql-client.cnf').write_text('[client]\nuser=aiagent\npassword=' + mysql + '\n')
    redis = (PRIVATE / 'redis-password').read_text().strip()
    (PRIVATE / 'redis.conf').write_text('bind 0.0.0.0\nappendonly yes\nrequirepass ' + redis + '\n')
    monitoring_secrets()
    for name in ['mysql-client.cnf', 'redis.conf']:
        (PRIVATE / name).chmod(0o600)


def monitoring_secrets():
    """只通过标准输入生成 bcrypt，命令行、日志和可跟踪配置不包含明文密码。"""
    password = (PRIVATE / 'prometheus-password').read_text().strip()
    file = PRIVATE / 'prometheus-web.yml'
    if not file.exists():
        result = subprocess.run(['/usr/sbin/htpasswd', '-niBC', '12', 'observer'], input=password + '\n',
                                text=True, capture_output=True, check=True)
        value = result.stdout.strip().split(':', 1)[1]
        file.write_text('basic_auth_users:\n  observer: ' + value + '\n')
    # 名称与首次配置保持一致，Grafana按名称匹配更新，不能只固定UID后任意改名。
    source = 'apiVersion: 1\ndatasources:\n  - name: AIAgent\n    uid: aiagent-prometheus\n'
    source += '    type: prometheus\n    url: http://prometheus:9090\n    access: proxy\n'
    source += '    basicAuth: true\n    basicAuthUser: observer\n    secureJsonData:\n'
    source += '      basicAuthPassword: ' + password + '\n'
    (PRIVATE / 'grafana-datasource.yml').write_text(source)
    # 容器以非宿主机用户读取；宿主机其他用户仍被0700父目录阻止。
    for name in ['prometheus-password', 'grafana-password', 'prometheus-web.yml', 'grafana-datasource.yml']:
        (PRIVATE / name).chmod(0o644)


def environment():
    """秘密经进程环境注入，不放在命令行或运行日志中。"""
    env = dict(os.environ)
    node_versions = sorted((Path.home() / '.nvm/versions/node').glob('v22.*/bin/node'))
    if node_versions:
        env['PATH'] = str(node_versions[-1].parent) + os.pathsep + env.get('PATH', '')
    env['LANG'] = 'en_US.UTF-8'
    java = subprocess.check_output(['/usr/libexec/java_home', '-v', '17'], text=True).strip()
    env.update({'JAVA_HOME': java, 'SERVER_ADDRESS': '127.0.0.1',
                'SPRING_DATASOURCE_URL': 'jdbc:mysql://127.0.0.1:23306/aiagent?connectionTimeZone=UTC',
                'SPRING_DATASOURCE_USERNAME': 'aiagent',
                'SPRING_DATASOURCE_PASSWORD': (PRIVATE / 'mysql-password').read_text().strip(),
                'SPRING_DATA_REDIS_HOST': '127.0.0.1', 'SPRING_DATA_REDIS_PORT': '26379',
                'SPRING_DATA_REDIS_PASSWORD': (PRIVATE / 'redis-password').read_text().strip(),
                'APP_OBSERVABILITY_ENABLED': 'true',
                'APP_OBSERVABILITY_ADMIN_ACTION': 'CREATE',
                'SPRING_PROFILES_ACTIVE': 'observation-local',
                'APP_SANDBOX_RUNTIME_TYPE': 'docker',
                'APP_API_SECURITY_AUTH_TOKEN': (PRIVATE / 'sandbox-token').read_text().strip(),
                'APP_SANDBOX_CLIENT_AUTH_TOKEN': (PRIVATE / 'sandbox-token').read_text().strip(), 'APP_OBSERVABILITY_ADMIN_USERNAME': 'observer',
                'APP_OBSERVABILITY_TENANT_ID': 'local-tenant',
                'APP_OBSERVABILITY_ADMIN_PASSWORD_FILE': str(PRIVATE / 'admin-password'),
                'APP_OBSERVABILITY_CURSOR_KEY_FILE': str(PRIVATE / 'cursor-key'),
                'APP_OBSERVABILITY_PROMETHEUS_PASSWORD_FILE': str(PRIVATE / 'prometheus-password'),
                'APP_OBSERVABILITY_METRICS_ENABLED': 'true',
                'APP_OBSERVABILITY_METRICS_PASSWORD_FILE': str(PRIVATE / 'prometheus-password'),
                'APP_ELASTICSEARCH_BASE_URL': 'http://127.0.0.1:29200'})
    return env


def compose(*arguments, input_data=None):
    """只操作固定的独立 Compose 项目，不对原有项目执行启停或数据清理。"""
    return subprocess.run(['docker', 'compose', '-f', str(ROOT / 'compose.observability.yml'), *arguments],
                          cwd=ROOT, input=input_data, text=True, check=True, capture_output=True)


def prepare():
    """1、启动专用依赖；2、等待健康；3、仅空库执行完整建表；4、显式初始化管理员。"""
    prepare_secrets()
    compose('up', '-d', 'mysql', 'redis', 'elasticsearch', 'prometheus', 'grafana')
    query = ['exec', '-T', 'mysql', 'mysql', '--defaults-extra-file=/run/secrets/mysql_client', '-h127.0.0.1']
    for _ in range(60):
        try:
            result = compose(*query, '-Nse', 'SELECT COUNT(*) FROM information_schema.tables '
                             'WHERE table_schema="aiagent"')
            break
        except subprocess.CalledProcessError:
            time.sleep(1)
    else:
        raise RuntimeError('专用数据库未就绪，未执行结构变更')
    if result.stdout.strip() == '0':
        ddl = (ROOT / 'app/agent-service/src/main/resources/db/agent-service-schema.sql').read_text()
        compose(*query, 'aiagent', input_data=ddl)
    subprocess.run([str(ROOT / 'gradlew'), ':app:agent-service:observationAdmin', '--offline', '--console=plain'],
                   cwd=ROOT, env=environment(), check=True)


def process_alive(pid):
    """仅识别本项目进程，避免重用 PID 时误停其他程序。"""
    result = subprocess.run(['ps', '-p', str(pid), '-o', 'command='], capture_output=True, text=True)
    return result.returncode == 0 and (str(ROOT) in result.stdout or str(FRONTEND) in result.stdout)


def launch(name, command, directory, env, processes):
    """后台进程记录标识与日志，重跑启动不重复占用已有本项目进程。"""
    existing = processes.get(name)
    if existing and process_alive(existing):
        return
    with (PRIVATE / (name + '.log')).open('a') as log:
        process = subprocess.Popen(command, cwd=directory, env=env, stdout=log,
                                   stderr=subprocess.STDOUT, start_new_session=True)
    processes[name] = process.pid
    (PRIVATE / 'processes.json').write_text(json.dumps(processes))


def frontend_command(env):
    """优先使用运行 PATH 中的 pnpm；已有 Vite 依赖时直接用 Node 启动同一 dev 入口，不安装依赖。"""
    pnpm = shutil.which('pnpm', path=env.get('PATH', ''))
    if pnpm:
        return [pnpm, '--dir', str(FRONTEND), 'dev']
    node = shutil.which('node', path=env.get('PATH', ''))
    vite = FRONTEND / 'node_modules/vite/bin/vite.js'
    package = json.loads((FRONTEND / 'package.json').read_text())
    if node and vite.is_file() and package.get('scripts', {}).get('dev') == 'vite --host 0.0.0.0':
        return [node, str(vite)]
    raise RuntimeError('未找到 pnpm 或已安装的 Node/Vite 开发入口；尚未启动应用进程。')


def start():
    """先构建真实代码，再启动后端与带代理的前端，不能使用旧 JAR 假冒新功能。"""
    prepare()
    env = environment()
    frontend = frontend_command(env)
    targets = [f':app:{name}:bootJar' for name in SERVICES]
    subprocess.run([str(ROOT / 'gradlew'), *targets, '--offline', '--console=plain'], cwd=ROOT, env=env, check=True)
    path = PRIVATE / 'processes.json'
    processes = json.loads(path.read_text()) if path.exists() else {}
    for name in SERVICES:
        jar = runtime_jar(name)
        service_env = dict(env, SERVER_PORT=str(PORTS[name]))
        launch(name, [str(Path(env['JAVA_HOME']) / 'bin/java'), '-Dfile.encoding=UTF-8',
                      '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', '-Xmx512m', '-jar', str(jar)],
               ROOT, service_env, processes)
    launch('frontend', [*frontend, '--host', '127.0.0.1',
                       '--port', '5173', '--strictPort'], FRONTEND, env, processes)
    print('进程已启动，正在检查健康；管理入口：http://127.0.0.1:5173/management/observability')
    wait_ready()
    status()


def wait_ready():
    """等待实际服务响应后才结束启动，超时明确报告日志位置而不是宣称启动成功。"""
    deadline = time.monotonic() + 60
    pending = set(PORTS)
    while pending and time.monotonic() < deadline:
        for name in list(pending):
            path = '/' if name == 'frontend' else '/actuator/health'
            try:
                with urllib.request.urlopen(f'http://127.0.0.1:{PORTS[name]}{path}', timeout=0.5) as response:
                    if response.status == 200:
                        pending.remove(name)
            except Exception:
                pass
        if pending:
            time.sleep(0.5)
    if pending:
        raise RuntimeError('服务启动未就绪：' + ','.join(sorted(pending)) + '；请查看.local/observability中的对应日志')


def runtime_jar(name):
    """运行固定摘要版本的程序包，后续构建不能覆盖 JVM 尚未读取的类和依赖。"""
    source = ROOT / 'app' / name / 'build/libs' / f'{name}-0.1.0-SNAPSHOT.jar'
    digest = hashlib.sha256(source.read_bytes()).hexdigest()[:20]
    directory = PRIVATE / 'releases'
    directory.mkdir(exist_ok=True)
    target = directory / f'{name}-{digest}.jar'
    if not target.exists():
        shutil.copyfile(source, target)
        target.chmod(0o400)
    return target


def restart():
    """先等旧实例退出再启动最新版本，确保不会同时占用端口或读取被覆盖的包。"""
    stop()
    start()


def status():
    """报告实际 HTTP 结果，启动进程不等同于已通过健康检查。"""
    for name, port in PORTS.items():
        path = '/' if name == 'frontend' else '/actuator/health'
        try:
            with urllib.request.urlopen(f'http://127.0.0.1:{port}{path}', timeout=2) as response:
                print(f'{name}: HTTP {response.status}，端口 {port}')
        except Exception as error:
            print(f'{name}: 尚未就绪，端口 {port}，{type(error).__name__}')


def stop():
    """只终止已登记且核实归属的宿主机进程，数据卷与容器数据保留。"""
    path = PRIVATE / 'processes.json'
    processes = json.loads(path.read_text()) if path.exists() else {}
    for name, pid in processes.items():
        if process_alive(pid):
            if os.getpgid(pid) == pid:
                os.killpg(pid, signal.SIGTERM)
            else:
                os.kill(pid, signal.SIGTERM)
            print(f'已发送停止信号：{name}')
    deadline = time.monotonic() + 35
    while any(process_alive(pid) for pid in processes.values()):
        if time.monotonic() >= deadline:
            raise RuntimeError('本项目进程尚未完成停止，未启动重叠实例；请检查对应服务日志')
        time.sleep(0.5)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['prepare', 'start', 'restart', 'status', 'stop'])
    action = parser.parse_args().action
    {'prepare': prepare, 'start': start, 'restart': restart, 'status': status, 'stop': stop}[action]()
