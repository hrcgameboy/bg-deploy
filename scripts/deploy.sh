#!/bin/bash
set -e  # 脚本执行出错时立即退出

# 加载环境变量
source ../.env

# 检查参数：必须传入新版本号
if [ $# -ne 1 ]; then
    echo "用法：$0 <新版本号>（例：$0 v2.0.0）"
    exit 1
fi
TARGET_VERSION=$1

# 步骤 1：探测当前激活环境和目标环境
echo "=== 步骤 1：探测环境 ==="
ACTIVE_ENV=$(./detect_env.sh)
if [ "$ACTIVE_ENV" == "blue" ]; then
    TARGET_ENV="green"
    TARGET_PORT=$GREEN_HOST_PORT
else
    TARGET_ENV="blue"
    TARGET_PORT=$BLUE_HOST_PORT
fi
echo "当前激活环境：$ACTIVE_ENV（端口：${ACTIVE_ENV}_HOST_PORT）"
echo "目标部署环境：$TARGET_ENV（端口：$TARGET_PORT）"
echo "部署版本：$TARGET_VERSION"

# 步骤 2：拉取代码（若使用 Git，无 Git 则注释此步骤，手动上传代码）
echo -e "\n=== 步骤 2：拉取代码 ==="
cd ../app
git pull origin main  # 替换为你的代码仓库分支

# 步骤 3：编译打包（无 Maven 则注释此步骤，手动放入 jar 包到 target 目录）
echo -e "\n=== 步骤 3：编译打包 ==="
mvn clean package -Dmaven.test.skip=true
if [ ! -f "target/$JAR_NAME" ]; then
    echo "错误：打包失败，未找到 target/$JAR_NAME"
    exit 1
fi

# 步骤 4：构建 Docker 镜像
echo -e "\n=== 步骤 4：构建 Docker 镜像 ==="
docker build -t $DOCKER_IMAGE --build-arg JAR_NAME=$JAR_NAME --build-arg CONTAINER_PORT=$CONTAINER_PORT .

# 步骤 5：部署目标环境容器
echo -e "\n=== 步骤 5：部署目标环境 $TARGET_ENV ==="
# 停止旧容器（若存在）
docker stop ${APP_NAME}-${TARGET_ENV} || true
docker rm ${APP_NAME}-${TARGET_ENV} || true
# 启动新容器（注入 ENV 和 VERSION 环境变量）
docker run -d \
  --name ${APP_NAME}-${TARGET_ENV} \
  -p $TARGET_PORT:$CONTAINER_PORT \
  -e ENV=$TARGET_ENV \
  -e VERSION=$TARGET_VERSION \
  --restart=always \
  $DOCKER_IMAGE

# 步骤 6：验证目标环境
echo -e "\n=== 步骤 6：验证目标环境 ==="
cd ../scripts
./verify_env.sh $TARGET_ENV $TARGET_VERSION

# 步骤 7：切换流量（修改 Nginx 配置）
echo -e "\n=== 步骤 7：切换流量到 $TARGET_ENV 环境 ==="
# 替换 Nginx 配置中的 proxy_pass（注释旧环境，启用新环境）
sed -i "s/proxy_pass http:\/\/${ACTIVE_ENV}_env;/#proxy_pass http:\/\/${ACTIVE_ENV}_env;/g" $NGINX_CONF_PATH
sed -i "s/#*proxy_pass http:\/\/${TARGET_ENV}_env;/proxy_pass http:\/\/${TARGET_ENV}_env;/g" $NGINX_CONF_PATH
# 重启 Nginx 使配置生效
systemctl restart $NGINX_SERVICE_NAME || docker restart nginx

# 步骤 8：验证流量切换结果
echo -e "\n=== 步骤 8：验证流量切换 ==="
FINAL_RESPONSE=$(curl -s http://127.0.0.1)
if echo "$FINAL_RESPONSE" | grep -q "Env: $TARGET_ENV, Version: $TARGET_VERSION"; then
    echo "流量切换成功！当前服务状态：$FINAL_RESPONSE"
else
    echo "警告：流量切换后验证失败，响应：$FINAL_RESPONSE"
    exit 1
fi

echo -e "\n=== 部署完成！==="
echo "当前激活环境：$TARGET_ENV"
echo "当前版本：$TARGET_VERSION"
echo "访问地址：http://服务器IP"