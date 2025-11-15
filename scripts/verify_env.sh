#!/bin/bash
# 加载环境变量
source ../.env

# 接收参数：目标环境（blue/green）、目标版本
TARGET_ENV=$1
TARGET_VERSION=$2

# 根据目标环境获取宿主机端口
if [ "$TARGET_ENV" == "blue" ]; then
    TARGET_PORT=$BLUE_HOST_PORT
else
    TARGET_PORT=$GREEN_HOST_PORT
fi

echo "开始验证目标环境：$TARGET_ENV（端口：$TARGET_PORT，版本：$TARGET_VERSION）"

# 1. 验证端口是否通
port_ok=0
for ((i=0; i<${HEALTH_CHECK_TIMEOUT}/${HEALTH_CHECK_INTERVAL}; i++)); do
    if nc -z 127.0.0.1 $TARGET_PORT; then
        port_ok=1
        echo "端口 $TARGET_PORT 已通"
        break
    fi
    echo "等待端口 $TARGET_PORT 就绪...（$((i+1))/${HEALTH_CHECK_TIMEOUT/${HEALTH_CHECK_INTERVAL}}）"
    sleep $HEALTH_CHECK_INTERVAL
done

if [ $port_ok -eq 0 ]; then
    echo "错误：目标环境 $TARGET_ENV 端口 $TARGET_PORT 未就绪，部署失败"
    exit 1
fi

# 2. 验证健康检查接口
health_ok=0
for ((i=0; i<${HEALTH_CHECK_TIMEOUT}/${HEALTH_CHECK_INTERVAL}; i++)); do
    HEALTH_STATUS=$(curl -s -o /dev/null -w "%{http_code}" http://127.0.0.1:$TARGET_PORT${HEALTH_CHECK_PATH})
    if [ "$HEALTH_STATUS" == "200" ]; then
        health_ok=1
        echo "健康检查通过（HTTP 200）"
        break
    fi
    echo "等待健康检查就绪...（当前状态码：$HEALTH_STATUS）"
    sleep $HEALTH_CHECK_INTERVAL
done

if [ $health_ok -eq 0 ]; then
    echo "错误：目标环境 $TARGET_ENV 健康检查失败，部署失败"
    exit 1
fi

# 3. 验证版本是否正确（可选）
VERSION_RESPONSE=$(curl -s http://127.0.0.1:$TARGET_PORT)
if echo "$VERSION_RESPONSE" | grep -q "Version: $TARGET_VERSION"; then
    echo "版本验证通过（当前版本：$TARGET_VERSION）"
else
    echo "警告：版本响应不匹配，实际响应：$VERSION_RESPONSE"
    exit 1
fi

echo "目标环境 $TARGET_ENV 验证通过！"
exit 0