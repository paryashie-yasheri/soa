FROM eclipse-temurin:17-jre

ARG MULE_VERSION=4.9.0
ARG MULE_SHA256=f66a8fac33918a2ba9c23993e8cc467eeddab80b79029fa0039d0a17851f97a8

ADD https://repository.mulesoft.org/nexus/content/repositories/releases/org/mule/distributions/mule-standalone/${MULE_VERSION}/mule-standalone-${MULE_VERSION}.tar.gz /tmp/mule.tar.gz

RUN echo "${MULE_SHA256}  /tmp/mule.tar.gz" | sha256sum --check \
    && mkdir -p /opt/mule \
    && tar -xzf /tmp/mule.tar.gz -C /opt/mule --strip-components=1 \
    && sed -i 's/wrapper.java.initmemory=1024/wrapper.java.initmemory=256/;s/wrapper.java.maxmemory=1024/wrapper.java.maxmemory=256/;s/wrapper.java.additional.6=-XX:MaxMetaspaceSize=256m/wrapper.java.additional.6=-XX:MaxMetaspaceSize=192m/;s/wrapper.java.additional.9=-XX:+AlwaysPreTouch/wrapper.java.additional.9=-XX:+UseG1GC/' /opt/mule/conf/wrapper.conf \
    && sed -i 's/org.mule.runtime.scheduler.uber.threadPool.coreSize=cores/org.mule.runtime.scheduler.uber.threadPool.coreSize=8/;s/org.mule.runtime.scheduler.uber.threadPool.maxSize=max(2, cores + ((mem - 245760) \/ 5120))/org.mule.runtime.scheduler.uber.threadPool.maxSize=32/' /opt/mule/conf/scheduler-pools.conf \
    && rm /tmp/mule.tar.gz

ENV MULE_HOME=/opt/mule \
    MULE_BASE=/opt/mule \
    JAVA_TOOL_OPTIONS="-XX:MaxMetaspaceSize=192m -XX:MaxDirectMemorySize=64m -XX:ActiveProcessorCount=2 -Xss512k -Djavax.net.ssl.trustStore=/opt/mule/soa-truststore.p12 -Djavax.net.ssl.trustStorePassword=changeit -Djavax.net.ssl.trustStoreType=PKCS12"

COPY tls/truststore.p12 /opt/mule/soa-truststore.p12
COPY mule/organization-rest-bridge/target/organization-rest-bridge-1.0.0-mule-application.jar /opt/mule/apps/

EXPOSE 8081
ENTRYPOINT ["/opt/mule/bin/mule", "console"]
