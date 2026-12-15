# syntax=docker/dockerfile:1
#
# 后端镜像：多阶段构建，运行层只保留 JRE 与 exec jar。
# 构建命令（仓库根目录）：
#   docker build -t oncall-copilot:local .
# 运行示例见 compose.yaml 与 docs/DEPLOYMENT.md。

# ---------- 构建阶段 ----------
FROM maven:3.10.0-eclipse-temurin-27 AS build
WORKDIR /workspace

# 先只复制 pom，利用层缓存预热依赖；源码改动不会让依赖重新下载。
COPY pom.xml ./
COPY oncall-common/pom.xml oncall-common/pom.xml
COPY alert-service/pom.xml alert-service/pom.xml
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -q -pl alert-service -am dependency:go-offline -DskipTests || true

COPY oncall-common/src oncall-common/src
COPY alert-service/src alert-service/src
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -pl alert-service -am package -DskipTests

# ---------- 运行阶段 ----------
FROM eclipse-temurin:25-jre-jammy AS runtime

# 容器内以非 root 运行；应用只写 /app/logs 与临时目录。
RUN groupadd --system --gid 1001 oncall \
 && useradd --system --uid 1001 --gid oncall --create-home --home-dir /home/oncall oncall \
 && mkdir -p /app/logs \
 && chown -R oncall:oncall /app

WORKDIR /app
COPY --from=build --chown=oncall:oncall /workspace/alert-service/target/alert-service-*-exec.jar /app/app.jar

USER oncall
EXPOSE 8080

# 容器里必须监听 0.0.0.0，否则端口映射不到宿主；本地直接跑 java -jar 时仍是 127.0.0.1。
ENV SERVER_ADDRESS=0.0.0.0 \
    SPRING_PROFILES_ACTIVE=mysql \
    TZ=UTC \
    JAVA_OPTS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"

HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --retries=3 \
  CMD ["bash", "-c", "exec 3<>/dev/tcp/127.0.0.1/8080 && printf 'GET /actuator/health HTTP/1.0\\r\\n\\r\\n' >&3 && head -n 1 <&3 | grep -q '200'"]

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
