FROM eclipse-temurin:17-jre

ARG MULE_VERSION=4.9.0
ARG MULE_SHA256=f66a8fac33918a2ba9c23993e8cc467eeddab80b79029fa0039d0a17851f97a8

ADD https://repository.mulesoft.org/nexus/content/repositories/releases/org/mule/distributions/mule-standalone/${MULE_VERSION}/mule-standalone-${MULE_VERSION}.tar.gz /tmp/mule.tar.gz

RUN echo "${MULE_SHA256}  /tmp/mule.tar.gz" | sha256sum --check \
    && mkdir -p /opt/mule \
    && tar -xzf /tmp/mule.tar.gz -C /opt/mule --strip-components=1 \
    && sed -i 's/^wrapper.java.initmemory=1024/wrapper.java.initmemory=256/; s/^wrapper.java.maxmemory=1024/wrapper.java.maxmemory=384/' /opt/mule/conf/wrapper.conf \
    && rm /tmp/mule.tar.gz

ENV MULE_HOME=/opt/mule \
    MULE_BASE=/opt/mule \
    JAVA_TOOL_OPTIONS="-XX:MaxMetaspaceSize=256m -XX:ActiveProcessorCount=2"

COPY mule/orgdirectory-rest-bridge/target/orgdirectory-rest-bridge-1.0.0-mule-application.jar /opt/mule/apps/

EXPOSE 8081
ENTRYPOINT ["/opt/mule/bin/mule", "console"]
