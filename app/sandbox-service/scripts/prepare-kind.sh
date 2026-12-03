#!/usr/bin/env sh
set -eu

SCRIPT_DIRECTORY=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
SERVICE_DIRECTORY=$(CDPATH= cd -- "$SCRIPT_DIRECTORY/.." && pwd)
CLUSTER_CONFIG="$SERVICE_DIRECTORY/src/test/kubernetes/kind-cluster.yaml"
BASE_DIRECTORY="$SERVICE_DIRECTORY/src/main/kubernetes/base"
RUNNER_DIRECTORY="$SERVICE_DIRECTORY/src/main/docker/python-runner"
CLUSTER_NAME="aiagent-sandbox"
RUNNER_IMAGE="aiagent/sandbox-python-runner:local"

# 1、复用已有集群或创建本地单节点集群。
if ! kind get clusters | grep -qx "$CLUSTER_NAME"; then
  kind create cluster --config "$CLUSTER_CONFIG"
fi

# 2、构建受控执行镜像并直接载入 kind，避免依赖外部镜像仓库。
docker build --tag "$RUNNER_IMAGE" "$RUNNER_DIRECTORY"
kind load docker-image --name "$CLUSTER_NAME" "$RUNNER_IMAGE"

# 3、安装命名空间、最小权限和默认拒绝网络策略。
kubectl apply -f "$BASE_DIRECTORY/namespace.yaml"
kubectl apply -f "$BASE_DIRECTORY/rbac.yaml"
kubectl apply -f "$BASE_DIRECTORY/network-policy.yaml"

kubectl wait --for=condition=Ready node --all --timeout=120s
