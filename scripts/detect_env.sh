#!/bin/bash
# 加载环境变量
source ../.env

# 核心逻辑：读取 Nginx 配置中的 proxy_pass，判断当前激活环境
ACTIVE_ENV=$(grep -E 'proxy_pass http://(blue|green)_env;' $NGINX_CONF_PATH | awk -F '//' '{print $2}' | awk -F '_env' '{print $1}')

# 兜底逻辑：若未检测到，默认激活 blue
if [ -z "$ACTIVE_ENV" ] || [[ ! "$ACTIVE_ENV" =~ ^(blue|green)$ ]]; then
    ACTIVE_ENV="blue"
fi

# 输出激活环境（供其他脚本调用）
echo "$ACTIVE_ENV"