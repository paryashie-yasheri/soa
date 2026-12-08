plugins {
    kotlin("jvm") version "2.1.20" apply false
    kotlin("plugin.allopen") version "2.1.20" apply false
    kotlin("plugin.spring") version "2.1.20" apply false
    id("org.springframework.boot") version "3.4.4" apply false
}

val postgresDriver by configurations.creating

dependencies {
    postgresDriver("org.postgresql:postgresql:42.7.5")
}

// WildFly loads the JDBC driver from a module directory, so the jar is staged inside the repo.
tasks.register("copyPostgresDriver") {
    group = "build"
    description = "Stages the PostgreSQL JDBC driver for the WildFly module."
    val configuration = postgresDriver
    val destination = layout.projectDirectory.file("wildfly/postgresql-module/postgresql-42.7.5.jar").asFile
    inputs.files(configuration)
    outputs.file(destination)
    doLast {
        val jar = configuration.files.single { it.name == "postgresql-42.7.5.jar" }
        destination.parentFile.mkdirs()
        jar.copyTo(destination, overwrite = true)
    }
}

// The services require a self-signed certificate; it is generated once and reused afterwards.
tasks.register("generateTls") {
    group = "build"
    description = "Creates the self-signed TLS material in tls/ if it is missing."
    val tlsDir = layout.projectDirectory.dir("tls").asFile
    val server = File(tlsDir, "server.p12")
    val truststore = File(tlsDir, "truststore.p12")
    val haproxyPem = File(tlsDir, "haproxy.pem")
    val crt = File(tlsDir, "server.crt")
    outputs.files(server, truststore, haproxyPem, crt)
    doLast {
        fun run(vararg command: String, environment: Map<String, String> = emptyMap()) {
            val builder = ProcessBuilder(*command).inheritIO()
            builder.environment().putAll(environment)
            val process = builder.start()
            check(process.waitFor() == 0) { "Command failed: ${command.joinToString(" ")}" }
        }
        fun capture(vararg command: String): String {
            val process = ProcessBuilder(*command).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            check(process.waitFor() == 0) { "Command failed: ${command.joinToString(" ")}\n$output" }
            return output
        }
        val keytool = File(System.getProperty("java.home"), "bin/keytool").absolutePath
        tlsDir.mkdirs()
        val hasDockerAlias = server.exists() && capture(
            keytool, "-list", "-v", "-alias", "soa-lab2", "-keystore", server.absolutePath, "-storepass", "changeit",
        ).contains("DNSName: app")
        if (server.exists() && !hasDockerAlias) {
            check(server.delete()) { "Could not replace the local TLS certificate without the Docker app SAN" }
            truststore.delete()
            crt.delete()
            if (haproxyPem.isDirectory) haproxyPem.deleteRecursively() else haproxyPem.delete()
        }
        if (!server.exists()) {
            run(keytool, "-genkeypair", "-alias", "soa-lab2", "-keyalg", "RSA", "-keysize", "3072", "-storetype", "PKCS12",
                "-keystore", server.absolutePath, "-storepass", "changeit", "-keypass", "changeit", "-validity", "825",
                "-dname", "CN=localhost, OU=SOA Lab, O=IFMO, C=RU",
                "-ext", "SAN=dns:localhost,dns:app,dns:helios,dns:se.ifmo.ru,dns:helios.cs.ifmo.ru,ip:127.0.0.1")
        }
        if (!crt.exists()) {
            run(keytool, "-exportcert", "-rfc", "-alias", "soa-lab2", "-keystore", server.absolutePath, "-storepass", "changeit", "-file", crt.absolutePath)
        }
        if (!truststore.exists()) {
            run(keytool, "-importcert", "-noprompt", "-alias", "soa-lab2", "-file", crt.absolutePath, "-storetype", "PKCS12",
                "-keystore", truststore.absolutePath, "-storepass", "changeit")
        }
        if (haproxyPem.isDirectory) {
            check(haproxyPem.deleteRecursively()) { "Could not remove invalid TLS path ${haproxyPem.absolutePath}" }
        }
        val validPem = if (haproxyPem.isFile) {
            ProcessBuilder("openssl", "x509", "-in", haproxyPem.absolutePath, "-noout")
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start()
                .waitFor() == 0
        } else false
        if (!validPem) {
            haproxyPem.delete()
            run(
                "openssl", "pkcs12", "-in", server.absolutePath, "-nodes", "-passin", "env:SOA_CERT_PASSWORD",
                "-out", haproxyPem.absolutePath,
                environment = mapOf("SOA_CERT_PASSWORD" to "changeit"),
            )
        }
        listOf(server, truststore, haproxyPem).forEach { file ->
            file.setReadable(false, false)
            file.setWritable(false, false)
            check(file.setReadable(true, true) && file.setWritable(true, true)) {
                "Could not restrict permissions on ${file.absolutePath}"
            }
        }
    }
}

tasks.register("e2eTest") {
    group = "verification"
    description = "Builds the WildFly deployment and runs the HTTPS end-to-end suite against it."
    dependsOn(":e2e-tests:test")
}

tasks.register("lab3Bundle") {
    group = "build"
    description = "Builds the Lab 3 EAR, compatibility WAR, caller replicas and UI."
    dependsOn("organizationEar", ":orgdirectory-service:war", ":spring-orgdirectory-service:bootJar", "uiWar")
}

val mulePackage by tasks.registering(Exec::class) {
    group = "build"
    description = "Packages the Mule REST-to-SOAP integration application."
    workingDir = rootProject.file("mule/orgdirectory-rest-bridge")
    val projectDirectory = workingDir.absolutePath
    val mavenCache = File(System.getProperty("user.home"), ".m2").absolutePath
    commandLine(
        "docker", "run", "--rm",
        "-v", "$projectDirectory:/src",
        "-v", "$mavenCache:/root/.m2",
        "-w", "/src",
        "maven:3.9.9-eclipse-temurin-17",
        "mvn", "-B", "-DskipTests", "package"
    )
}

tasks.register<Exec>("lab3StackUp") {
    group = "application"
    description = "Starts the local Lab 3 WildFly, Consul, Spring Boot replicas and HAProxy stack."
    dependsOn("lab3Bundle", "mulePackage", "generateTls", "copyPostgresDriver")
    workingDir = rootProject.projectDir
    commandLine("bash", "wildfly/run-local-stack.sh")
}

tasks.register<Exec>("lab3StackDown") {
    group = "application"
    description = "Stops the local Lab 3 containers while preserving database and object-store volumes."
    workingDir = rootProject.projectDir
    commandLine("docker", "compose", "-f", "wildfly/compose.yaml", "down")
}

tasks.register<Exec>("lab3StackReset") {
    group = "application"
    description = "Stops the local Lab 3 stack and deletes its disposable database and object-store volumes."
    workingDir = rootProject.projectDir
    commandLine("docker", "compose", "-f", "wildfly/compose.yaml", "down", "-v")
}

// Build the Bun/Vite client as a fully static app for the /ui context.
val frontendInstall by tasks.registering(Exec::class) {
    group = "build"
    workingDir("frontend")
    inputs.files("frontend/package.json", "frontend/bun.lock")
    outputs.dir("frontend/node_modules")
    commandLine("bun", "install", "--frozen-lockfile")
}
val frontendBuild by tasks.registering(Exec::class) {
    group = "build"
    dependsOn(frontendInstall)
    workingDir("frontend")
    inputs.files(fileTree("frontend/src"), fileTree("frontend/scripts"), fileTree("frontend/docs"), fileTree("openapi"), file("frontend/index.html"), fileTree("frontend") { include("tsconfig*.json") }, file("frontend/package.json"), file("frontend/bun.lock"), file("frontend/vite.config.ts"))
    outputs.dir("frontend/dist")
    commandLine("bun", "run", "build")
}

tasks.register<Zip>("uiWar") {
    group = "build"
    dependsOn(frontendBuild)
    archiveFileName.set("ui.war")
    destinationDirectory.set(layout.buildDirectory.dir("libs"))
    from("frontend/dist")
}

tasks.register<Zip>("organizationEar") {
    group = "build"
    description = "Packages the organization web module and its EJB-JAR into an EAR."
    dependsOn(":organization-ejb:jar", ":organization-web:war")
    archiveBaseName.set("organization-service")
    archiveVersion.set("")
    archiveFileName.set("organization-service.ear")
    archiveVersion.set("")
    archiveFileName.set("organization-service.ear")
    archiveExtension.set("ear")
    destinationDirectory.set(layout.buildDirectory.dir("libs"))
    from(project(":organization-ejb").layout.buildDirectory.file("libs/organization-ejb.jar"))
    from(project(":organization-web").layout.buildDirectory.file("libs/organization-web.war"))
    // Kotlin classes in the EJB module need the matching stdlib at runtime on WildFly.
    from(project(":organization-ejb").configurations.getByName("runtimeClasspath").filter { it.isFile && it.extension == "jar" }) {
        into("lib")
    }
    from("organization-web/src/main/application")
}
