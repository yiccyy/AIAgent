# 固定基础镜像摘要，避免相同标签后续漂移到未经验证的内容。
FROM python:3.12-alpine@sha256:4c47124a8391cb7a9f571164147d154777cf012a4ece5f86097130d7a4478111

COPY sandbox_runner.py /opt/aiagent/sandbox_runner.py

USER 65534:65534
ENTRYPOINT ["python", "-I", "-S", "-B", "/opt/aiagent/sandbox_runner.py"]
