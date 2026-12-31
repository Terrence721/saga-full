plugins {
    java
    jacoco
    id("org.springframework.boot") version "4.2.1"
    id("io.spring.dependency-management") version "1.1.7"
}

group = "com.example.saga"
version = "1.0.0"

springBoot {
    mainClass.set("com.example.saga.user.UserServiceApplication")
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

repositories {
    mavenCentral()
    maven { url = uri("https://repo.spring.io/milestone") }
}

dependencies {
    implementation(project(":user-contract"))

    // Boot 4's BOM manages io.grpc:grpc-bom (1.84.1) directly, so no
    // spring-grpc-dependencies BOM import is needed to hold protobuf-java up:
    // the version spring-grpc's BOM used to drag down to 3.25.6 is no longer in
    // play. Still declared explicitly rather than inherited from user-contract's
    // api(), because user-contract's generated classes are compiled against this
    // exact major (their <clinit> touches RuntimeVersion$RuntimeDomain, added in
    // 4.27+) and a silent downgrade here reproduces as NoClassDefFoundError the
    // instant a message class loads.
    implementation("com.google.protobuf:protobuf-java:4.36.2")

    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("io.micrometer:micrometer-registry-prometheus")
    implementation("io.micrometer:micrometer-tracing-bridge-otel")
    implementation("io.opentelemetry:opentelemetry-exporter-otlp")
    implementation("org.jspecify:jspecify:1.0.0")
    // Boot 4 moved Flyway's autoconfiguration out of spring-boot-autoconfigure into its own
    // spring-boot-flyway module, only pulled by spring-boot-starter-flyway: bare flyway-core
    // provides no FlywayAutoConfiguration, so with jpa.hibernate.ddl-auto: none the H2
    // schema from db/migration never gets applied (full app context and @DataJpaTest both).
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-grpc-server")

    // Spring Security's crypto module for password hashing, instead of the
    // unmaintained standalone jbcrypt library the reference structure used -
    // actively maintained and already audited as part of the Spring ecosystem.
    implementation("org.springframework.security:spring-security-crypto")

    implementation("com.auth0:java-jwt:4.4.0")

    runtimeOnly("com.h2database:h2")
    runtimeOnly("org.postgresql:postgresql")
    runtimeOnly("org.flywaydb:flyway-database-postgresql")

    // Version left to Boot 4.2.1's BOM (lombok 1.18.48). The pin to 1.18.42
    // existed because Boot 3.4.1 managed 1.18.36, which predates JDK 25
    // javac-internals support and fails annotation processing with
    // NoSuchFieldException: TypeTag :: UNKNOWN; the managed version now carries
    // that support.
    compileOnly("org.projectlombok:lombok")
    annotationProcessor("org.projectlombok:lombok")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    // Boot 4 split the test slices out of spring-boot-test-autoconfigure into per-technology
    // modules (@DataJpaTest moved to spring-boot-data-jpa-test) and starter-test no longer
    // pulls them, so the slice these tests use is declared explicitly.
    testImplementation("org.springframework.boot:spring-boot-starter-data-jpa-test")
    testImplementation("io.grpc:grpc-testing")

    // grpc-testing's own POM declares grpc-inprocess at runtime scope only,
    // so InProcessServerBuilder/InProcessChannelBuilder resolve at test
    // runtime but aren't visible to testCompileClasspath without this. Versioned
    // to match the grpc line Boot 4.2.1's BOM manages (grpc-bom 1.84.1) rather
    // than an independent 1.85.x, so test-only grpc artifacts can't outvete the
    // runtime ones.
    testImplementation("io.grpc:grpc-inprocess")

    // Versions left to Boot 4.2.1's BOM (mockito 5.24.0, byte-buddy 1.18.17).
    // The pins here existed because Boot 3.4.1 managed mockito 5.14.2 with
    // ByteBuddy 1.15.11, which only supports up to Java 23 and fails mocking on
    // JDK 25 with IllegalArgumentException in OpenedClassReader.
    testImplementation("org.mockito:mockito-core")
    testImplementation("org.mockito:mockito-junit-jupiter")
    testImplementation("net.bytebuddy:byte-buddy")
    testImplementation("net.bytebuddy:byte-buddy-agent")

    // spring-boot-starter-test doesn't pull this in on its own; without it,
    // Gradle's useJUnitPlatform() has nothing to actually launch tests with.
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

jacoco {
    toolVersion = "0.8.13"
}

tasks.withType<Test> {
    finalizedBy(tasks.jacocoTestReport)
}

tasks.jacocoTestReport {
    reports {
        xml.required.set(true)
        html.required.set(true)
        csv.required.set(false)
    }
}

tasks.withType<Test> {
    useJUnitPlatform()
    jvmArgumentProviders.add(object : CommandLineArgumentProvider {
        override fun asArguments(): Iterable<String> {
            val jar = project.configurations.testRuntimeClasspath.get()
                .resolve().firstOrNull { it.name.startsWith("mockito-core") }
            return if (jar != null) listOf("-javaagent:${jar.absolutePath}") else emptyList()
        }
    })
}
