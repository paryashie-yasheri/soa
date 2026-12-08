plugins {
    kotlin("jvm")
    kotlin("plugin.spring")
    id("org.springframework.boot")
}

group = "ru.ifmo.soa"
version = "1.0.0"

dependencies {
    implementation(platform("org.springframework.boot:spring-boot-dependencies:3.4.4"))
    implementation("org.springframework.boot:spring-boot-starter-web:3.4.4")
    implementation("org.springframework.boot:spring-boot-starter-jdbc:3.4.4")
    implementation("org.apache.cxf:cxf-spring-boot-starter-jaxws:4.1.1")
    runtimeOnly("com.sun.xml.messaging.saaj:saaj-impl:3.0.4")
    implementation("org.liquibase:liquibase-core")
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin")
    implementation(platform("software.amazon.awssdk:bom:2.55.8"))
    implementation("software.amazon.awssdk:s3")
    implementation("org.apache.pdfbox:pdfbox:3.0.8")
    implementation(kotlin("reflect"))
    implementation(kotlin("stdlib"))
    runtimeOnly("org.postgresql:postgresql:42.7.5")
    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.12.1")
}

java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach { compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
tasks.test { useJUnitPlatform() }
