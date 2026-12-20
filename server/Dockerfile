# 在构建阶段编译固定版本的离线 Git，运行层仅保留文件工具。
FROM mcr.microsoft.com/openjdk/jdk:21-ubuntu@sha256:4a7054bb929f97b1ba73bda10cbd3d3b51904936b3388303832022af618d4e60 AS compiler
RUN sed -i 's|http://|https://|g' /etc/apt/sources.list && apt-get update && apt-get install -y --no-install-recommends gcc libc6-dev make zlib1g-dev xz-utils
COPY git.tar.xz /tmp/
RUN cd /tmp && echo 'f0b0bf89264b9bd2e1c640363e7529643989da76281600473c50745cd34a607f  git.tar.xz' | sha256sum -c - && tar xf git.tar.xz && cd git-2.56.1 && make -j4 NO_CURL=1 NO_OPENSSL=1 NO_GETTEXT=1 NO_EXPAT=1 NO_PERL=1 NO_TCLTK=1 NO_RUST=1 git && strip git

FROM mcr.microsoft.com/openjdk/jdk:21-ubuntu@sha256:4a7054bb929f97b1ba73bda10cbd3d3b51904936b3388303832022af618d4e60
COPY --from=compiler /tmp/git-2.56.1/git /usr/local/bin/git
RUN java -version && javac -version && git --version
# 镜像只复制离线执行入口、校验规则与 JSON 依赖。
COPY lib/jackson-annotations-*.jar lib/jackson-core-3*.jar lib/jackson-databind-3*.jar /opt/lib/
COPY Check.java /opt/Check.java
COPY classes/ /opt/classes/
ENV HOME=/tmp/home
USER 101:101
ENTRYPOINT ["java","-Xmx192m","-XX:ActiveProcessorCount=1","-Duser.home=/tmp/home","-cp","/opt/classes:/opt/lib/*","io.devflow.worker.Worker"]
