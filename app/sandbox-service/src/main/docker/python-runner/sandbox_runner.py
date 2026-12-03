"""在执行容器内运行用户脚本，并输出可由控制面可靠解析的有界结果。"""

import base64
import os
import signal
import subprocess
import sys
import threading


RESULT_PREFIX = "AIA_SANDBOX_RESULT_V1|"
TRUNCATED_MARKER = "\n...[输出已截断]".encode("utf-8")


class LimitedOutput:
    """持续排空子进程输出，但只保留配置允许的最大字节数。"""

    def __init__(self, maximum_bytes):
        self.maximum_bytes = maximum_bytes
        self.content = bytearray()
        self.truncated = False

    def drain(self, stream):
        while True:
            chunk = stream.read(4096)
            if not chunk:
                break
            remaining = self.maximum_bytes - len(self.content)
            if remaining > 0:
                self.content.extend(chunk[:remaining])
            self.truncated = self.truncated or len(chunk) > remaining

    def value(self):
        if self.truncated:
            return bytes(self.content) + TRUNCATED_MARKER
        return bytes(self.content)


def encoded(value):
    """Base64 避免用户输出破坏单行结果协议。"""
    return base64.b64encode(value).decode("ascii")


def emit_result(status, exit_code, standard_output, standard_error):
    code_text = "" if exit_code is None else str(exit_code)
    fields = [status, code_text, encoded(standard_output), encoded(standard_error)]
    print(RESULT_PREFIX + "|".join(fields), flush=True)


def terminate_process(process):
    try:
        os.killpg(process.pid, signal.SIGKILL)
    except ProcessLookupError:
        return


def run_script():
    maximum_bytes = int(os.environ["SANDBOX_MAXIMUM_OUTPUT_BYTES"])
    timeout_seconds = int(os.environ["SANDBOX_TIMEOUT_SECONDS"])
    command = [sys.executable, "-I", "-S", "-B", "/sandbox/source/sandbox.py"]
    process = subprocess.Popen(
        command,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        start_new_session=True,
    )
    standard_output = LimitedOutput(maximum_bytes)
    standard_error = LimitedOutput(maximum_bytes)
    readers = start_readers(process, standard_output, standard_error)
    timed_out = wait_for_process(process, timeout_seconds)
    for reader in readers:
        reader.join()
    status = "TIMED_OUT" if timed_out else ("SUCCESS" if process.returncode == 0 else "FAILED")
    exit_code = None if timed_out else process.returncode
    emit_result(status, exit_code, standard_output.value(), standard_error.value())
    return 124 if timed_out else process.returncode


def start_readers(process, standard_output, standard_error):
    output_reader = threading.Thread(target=standard_output.drain, args=(process.stdout,))
    error_reader = threading.Thread(target=standard_error.drain, args=(process.stderr,))
    output_reader.start()
    error_reader.start()
    return output_reader, error_reader


def wait_for_process(process, timeout_seconds):
    try:
        process.wait(timeout=timeout_seconds)
        return False
    except subprocess.TimeoutExpired:
        terminate_process(process)
        process.wait()
        return True


def main():
    try:
        return run_script()
    except Exception as exception:
        message = ("沙箱结果收集器异常: " + str(exception)).encode("utf-8", errors="replace")
        emit_result("FAILED", 125, b"", message)
        return 125


if __name__ == "__main__":
    sys.exit(main())
