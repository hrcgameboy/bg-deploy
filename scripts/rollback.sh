#!/bin/bash
set -e

# 加载环境变量
source ../.env

echo "=== 开始回滚 ==="

# 步骤 1：探测当前激活环境和回滚目标环境
ACTIVE_ENV=$(./detect_env.sh)
if [ "$ACTIVE_ENV" == "blue" ]; then
    ROLLBACK_ENV="green"
else
    ROLLBACK_ENV="blue"
fi
echo "当前激活环境：$ACTIVE_ENV"
echo "回滚目标环境：$ROLLBACK_ENV"

# 步骤 2：验证回滚环境是否存在（容器是否运行）
if ! docker ps | grep -q "${APP_NAME}-${ROLLBACK_ENV}"; then
    echo "错误：回滚环境 $ROLLBACK_ENV 的容器未运行，无法回滚"
    exit 1
fi

# 步骤 3：切换流量到回滚环境
echo "切换流量到 $ROLLBACK_ENV 环境..."
sed -i "s/proxy_pass http:\/\/${ACTIVE_ENV}_env;/#proxy_pass http:\/\/${ACTIVE_ENV}_env;/g" $NGINX_CONF_PATH
sed -i "s/#*proxy_pass http:\/\/${ROLLBACK_ENV}_env;/proxy_pass http:\/\/${ROLLBACK_ENV}_env;/g" $NGINX_CONF_PATH
systemctl restart $NGINX_SERVICE_NAME || docker restart nginx

# 步骤 4：验证回滚结果
ROLLBACK_RESPONSE=$(curl -s http://127.0.0.1)
if echo "$ROLLBACK_RESPONSE" | grep -q "Env: $ROLLBACK_ENV"; then
    echo "回滚成功！当前服务状态：$ROLLBACK_RESPONSE"
else
    echo "警告：回滚后验证失败，响应：$ROLLBACK_RESPONSE"
    exit 1
fi

echo -e "\n=== 回滚完成！==="