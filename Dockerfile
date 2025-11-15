FROM openjdk:8-jre-slim
WORKDIR /app
# 复制 jar 包到容器（JAR_NAME 从 .env 传入）
COPY target/${JAR_NAME} app.jar
# 容器内部端口（从 .env 传入）
EXPOSE ${CONTAINER_PORT}
# 注入 ENV（蓝/绿）和 VERSION 环境变量
ENTRYPOINT ["sh", "-c", "java -jar app.jar --env=${ENV} --version=${VERSION}"]