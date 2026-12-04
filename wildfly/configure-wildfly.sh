#!/usr/bin/env bash
# Applies the WildFly configuration (TLS-only listener, PostgreSQL data source) used by both
# the local Docker verification stack and the helios deployment. Values are injected through
# environment variables so the data source password can come from ~/.pgpass without ever
# being written into the repository.
#
# The script is safe to re-run: creation is attempted first (it only succeeds on a pristine
# configuration), then the mutable attributes are reconciled so a changed database or port
# takes effect without reinstalling WildFly.
set -euo pipefail
umask 077

WILDFLY_HOME="${WILDFLY_HOME:?WILDFLY_HOME must point to the WildFly installation}"
SOA_HTTP_PORT="${SOA_HTTP_PORT:-61810}"
SOA_HTTPS_PORT="${SOA_HTTPS_PORT:-61811}"
SOA_HTTPS_REDIRECT_PORT="${SOA_HTTPS_REDIRECT_PORT:-$SOA_HTTPS_PORT}"
SOA_PUBLIC_HOST="${SOA_PUBLIC_HOST:-helios.cs.ifmo.ru}"
SOA_KEYSTORE_PASSWORD="${SOA_KEYSTORE_PASSWORD:-changeit}"
SOA_TRUSTSTORE_PASSWORD="${SOA_TRUSTSTORE_PASSWORD:-changeit}"
SOA_JDBC_URL="${SOA_JDBC_URL:?SOA_JDBC_URL is required}"
SOA_DB_USER="${SOA_DB_USER:?SOA_DB_USER is required}"
SOA_DB_PASSWORD="${SOA_DB_PASSWORD:?SOA_DB_PASSWORD is required}"
SOA_ORGANIZATION_URL="${SOA_ORGANIZATION_URL:-https://localhost:${SOA_HTTPS_PORT}}"
SOA_EJB_POOL_SIZE="${SOA_EJB_POOL_SIZE:-20}"
SOA_CONSUL_URL="${SOA_CONSUL_URL:-http://127.0.0.1:8500}"
SOA_CONSUL_SERVICE_ADDRESS="${SOA_CONSUL_SERVICE_ADDRESS:-127.0.0.1}"
SOA_CONSUL_SERVICE_PORT="${SOA_CONSUL_SERVICE_PORT:-$SOA_HTTPS_PORT}"

export SOA_JDBC_URL SOA_DB_USER SOA_DB_PASSWORD SOA_KEYSTORE_PASSWORD SOA_TRUSTSTORE_PASSWORD SOA_ORGANIZATION_URL
export SOA_EJB_POOL_SIZE SOA_CONSUL_URL SOA_CONSUL_SERVICE_ADDRESS SOA_CONSUL_SERVICE_PORT

# Shared hosts often cap the account's address space, while the JVM would otherwise size its
# heap to a quarter of physical RAM. Pin a small heap for the embedded server used by the CLI.
CLI_JAVA_OPTS="${SOA_CLI_JAVA_OPTS:--Xms64m -Xmx512m}"
WORK="$(mktemp -d "$WILDFLY_HOME/standalone/configuration/soa-cli.XXXXXX")"
trap 'rm -rf "$WORK"' EXIT

cat > "$WORK/remoting.cli" <<'CLI_EOF'
if (outcome == success) of /subsystem=remoting/http-connector=http-remoting-connector:read-resource()
  /subsystem=remoting/http-connector=http-remoting-connector:write-attribute(name=connector-ref, value=https)
else
  /subsystem=remoting/http-connector=http-remoting-connector:add(connector-ref=https,sasl-authentication-factory=application-sasl-authentication)
end-if
if (outcome != success) of /subsystem=ejb3/service=remote:read-resource()
  /subsystem=ejb3/service=remote:add(connectors=[http-remoting-connector],thread-pool-name=default)
end-if
CLI_EOF

cat > "$WORK/create.cli" <<CLI_EOF
embed-server --server-config=standalone.xml --std-out=echo
$(cat "$WORK/remoting.cli")

# Keep the remote EJB view used by the JAX-RS WAR, but move it off the plaintext listener.

# Keep an HTTP listener only to redirect requests to the HTTPS socket.
# Remove the stock listener name before adding our redirect-only listener.
/subsystem=undertow/server=default-server/http-listener=default:remove()
/socket-binding-group=standard-sockets/socket-binding=http:write-attribute(name=port, value=${SOA_HTTP_PORT})
/subsystem=undertow/server=default-server/http-listener=http:add(socket-binding=http, redirect-socket=https)
/subsystem=undertow/configuration=filter/rewrite=http-to-https:add(target="https://${SOA_PUBLIC_HOST}:${SOA_HTTPS_REDIRECT_PORT}%U%q", redirect=true)
/subsystem=undertow/server=default-server/host=default-host/filter-ref=http-to-https:add(predicate="equals(%p, ${SOA_HTTP_PORT})")
/socket-binding-group=standard-sockets/socket-binding=https:write-attribute(name=port, value=${SOA_HTTPS_PORT})

# Configurable strict maximum pool used by the Stateless Session Beans.
/subsystem=ejb3/strict-max-bean-instance-pool=soa-stateless-pool:add(max-pool-size=${SOA_EJB_POOL_SIZE},timeout=5,timeout-unit=MINUTES)

# Elytron TLS material (self-signed server certificate plus its own trust store).
/subsystem=elytron/key-store=soaKeystore:add(path=soa-server.p12, relative-to=jboss.server.config.dir, type=PKCS12, credential-reference={clear-text=\${env.SOA_KEYSTORE_PASSWORD}})
/subsystem=elytron/key-manager=soaKeyManager:add(key-store=soaKeystore, credential-reference={clear-text=\${env.SOA_KEYSTORE_PASSWORD}})
/subsystem=elytron/key-store=soaTruststore:add(path=soa-truststore.p12, relative-to=jboss.server.config.dir, type=PKCS12, credential-reference={clear-text=\${env.SOA_TRUSTSTORE_PASSWORD}})
/subsystem=elytron/trust-manager=soaTrustManager:add(key-store=soaTruststore)
/subsystem=elytron/server-ssl-context=soaSsl:add(key-manager=soaKeyManager, trust-manager=soaTrustManager, protocols=["TLSv1.2","TLSv1.3"])
/subsystem=undertow/server=default-server/https-listener=https:write-attribute(name=ssl-context, value=soaSsl)

# PostgreSQL driver and the shared schema data source.
/subsystem=datasources/jdbc-driver=postgresql:add(driver-name=postgresql, driver-module-name=org.postgresql, driver-class-name=org.postgresql.Driver)
/subsystem=datasources/data-source=SoaDS:add(jndi-name=java:jboss/datasources/SoaDS, driver-name=postgresql, connection-url="\${env.SOA_JDBC_URL}", user-name="\${env.SOA_DB_USER}", password="\${env.SOA_DB_PASSWORD}", enabled=true, use-java-context=true, min-pool-size=1, max-pool-size=10, background-validation=true, background-validation-millis=10000, validate-on-match=false)

# Where the directory service reaches the organization service.
/system-property=organization-service.url:add(value="\${env.SOA_ORGANIZATION_URL}")
/system-property=soa.consul.url:add(value="\${env.SOA_CONSUL_URL}")
/system-property=soa.consul.service.address:add(value="\${env.SOA_CONSUL_SERVICE_ADDRESS}")
/system-property=soa.consul.service.port:add(value="\${env.SOA_CONSUL_SERVICE_PORT}")

stop-embedded-server
CLI_EOF

legacy_commands=""
if [[ "${SOA_DISABLE_LEGACY_DEPLOYMENTS:-false}" == true ]]; then
  for archive in ROOT.war orgdirectory.war; do
    legacy_commands+="$(cat <<CLI_EOF
if (result == true) of /deployment=$archive:read-attribute(name=enabled)
  /deployment=$archive:undeploy()
end-if
CLI_EOF
)"$'\n'
  done
fi

cat > "$WORK/update.cli" <<CLI_EOF
embed-server --server-config=standalone.xml --std-out=echo
$(cat "$WORK/remoting.cli")
if (outcome != success) of /extension=org.wildfly.extension.microprofile.openapi-smallrye:read-resource()
  /extension=org.wildfly.extension.microprofile.openapi-smallrye:add()
end-if
if (outcome != success) of /subsystem=microprofile-openapi-smallrye:read-resource()
  /subsystem=microprofile-openapi-smallrye:add()
end-if
if (outcome == success) of /subsystem=undertow/server=default-server/http-listener=default:read-resource()
  /subsystem=undertow/server=default-server/http-listener=default:remove()
end-if
/socket-binding-group=standard-sockets/socket-binding=http:write-attribute(name=port, value=${SOA_HTTP_PORT})
if (outcome != success) of /subsystem=undertow/server=default-server/http-listener=http:read-resource()
  /subsystem=undertow/server=default-server/http-listener=http:add(socket-binding=http, redirect-socket=https)
end-if
/subsystem=undertow/server=default-server/http-listener=http:write-attribute(name=redirect-socket, value=https)
if (outcome == success) of /subsystem=undertow/server=default-server/host=default-host/filter-ref=http-to-https:read-resource()
  /subsystem=undertow/server=default-server/host=default-host/filter-ref=http-to-https:remove()
end-if
if (outcome == success) of /subsystem=undertow/configuration=filter/rewrite=http-to-https:read-resource()
  /subsystem=undertow/configuration=filter/rewrite=http-to-https:remove()
end-if
/subsystem=undertow/configuration=filter/rewrite=http-to-https:add(target="https://${SOA_PUBLIC_HOST}:${SOA_HTTPS_REDIRECT_PORT}%U%q", redirect=true)
/subsystem=undertow/server=default-server/host=default-host/filter-ref=http-to-https:add(predicate="equals(%p, ${SOA_HTTP_PORT})")
/socket-binding-group=standard-sockets/socket-binding=https:write-attribute(name=port, value=${SOA_HTTPS_PORT})
/subsystem=undertow/server=default-server/https-listener=https:write-attribute(name=ssl-context, value=soaSsl)
/subsystem=datasources/data-source=SoaDS:write-attribute(name=connection-url, value="\${env.SOA_JDBC_URL}")
/subsystem=datasources/data-source=SoaDS:write-attribute(name=user-name, value="\${env.SOA_DB_USER}")
/subsystem=datasources/data-source=SoaDS:write-attribute(name=password, value="\${env.SOA_DB_PASSWORD}")
/system-property=organization-service.url:write-attribute(name=value, value="\${env.SOA_ORGANIZATION_URL}")
if (outcome != success) of /subsystem=ejb3/strict-max-bean-instance-pool=soa-stateless-pool:read-resource()
  /subsystem=ejb3/strict-max-bean-instance-pool=soa-stateless-pool:add(max-pool-size=${SOA_EJB_POOL_SIZE},timeout=5,timeout-unit=MINUTES)
else
  /subsystem=ejb3/strict-max-bean-instance-pool=soa-stateless-pool:write-attribute(name=max-pool-size, value=${SOA_EJB_POOL_SIZE})
end-if
if (outcome != success) of /system-property=soa.consul.url:read-resource()
  /system-property=soa.consul.url:add(value="\${env.SOA_CONSUL_URL}")
else
  /system-property=soa.consul.url:write-attribute(name=value, value="\${env.SOA_CONSUL_URL}")
end-if
if (outcome != success) of /system-property=soa.consul.service.address:read-resource()
  /system-property=soa.consul.service.address:add(value="\${env.SOA_CONSUL_SERVICE_ADDRESS}")
else
  /system-property=soa.consul.service.address:write-attribute(name=value, value="\${env.SOA_CONSUL_SERVICE_ADDRESS}")
end-if
if (outcome != success) of /system-property=soa.consul.service.port:read-resource()
  /system-property=soa.consul.service.port:add(value="\${env.SOA_CONSUL_SERVICE_PORT}")
else
  /system-property=soa.consul.service.port:write-attribute(name=value, value="\${env.SOA_CONSUL_SERVICE_PORT}")
end-if
${legacy_commands}
stop-embedded-server
CLI_EOF

if grep -q 'pool-name="SoaDS"' "$WILDFLY_HOME/standalone/configuration/standalone.xml"; then
  # Already configured: reconcile the mutable attributes only.
  JAVA_OPTS="$CLI_JAVA_OPTS" "${WILDFLY_HOME}/bin/jboss-cli.sh" --file="$WORK/update.cli"
else
  JAVA_OPTS="$CLI_JAVA_OPTS" "${WILDFLY_HOME}/bin/jboss-cli.sh" --file="$WORK/create.cli"
  JAVA_OPTS="$CLI_JAVA_OPTS" "${WILDFLY_HOME}/bin/jboss-cli.sh" --file="$WORK/update.cli"
fi
