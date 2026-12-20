# 独立 CLI 镜像，不包含模型密钥、应用代码和本机配置。
FROM mcr.microsoft.com/openjdk/jdk:21-ubuntu@sha256:4a7054bb929f97b1ba73bda10cbd3d3b51904936b3388303832022af618d4e60
COPY --chmod=0555 codex /usr/local/bin/codex
COPY Relay.java /opt/Relay.java
RUN javac /opt/Relay.java
ENV HOME=/tmp CODEX_HOME=/tmp/codex
USER 101:101
WORKDIR /tmp
RUN test "$(codex --version)" = "codex-cli 0.179.0"
ENTRYPOINT ["java","-Xmx64m","-cp","/opt","Relay"]
