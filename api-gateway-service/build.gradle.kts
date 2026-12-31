plugins {
    java
    jacoco
    id("org.springframework.boot") version "4.2.1"
    id("io.spring.dependency-management") version "1.1.7"
}

group = "com.example.saga"
version = "1.0.0"

springBoot {
    mainClass.set("com.example.saga.gateway.ApiGatewayServiceApplication")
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

// Spring Cloud release trains pair with one Spring Boot minor line: 2025.1.x
// targets Boot 4.0.x and stops there, 2026.0.x targets Boot 4.2.x. There is no
// train for Boot 4.1.x, so Boot 4.2.1 and 2026.0.1 (Spring Cloud Gateway 5.1.1)
// move together.
extra["springCloudVersion"] = "2026.0.1"

dependencies {
    implementation(project(":user-contract"))

    // Declared explicitly rather than inherited from user-contract's api():
    // Boot 4.2.1's BOM currently manages the same 4.36.2, but the version that
    // user-contract's generated message classes were compiled against has to
    // match what loads them at runtime, so it's pinned here rather than left to
    // whatever a future BOM decides to manage.
    implementation("com.google.protobuf:protobuf-java:4.36.2")

    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("io.micrometer:micrometer-registry-prometheus")
    implementation("io.micrometer:micrometer-tracing-bridge-otel")
    implementation("io.opentelemetry:opentelemetry-exporter-otlp")
    implementation("org.jspecify:jspecify:1.0.1")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-webflux")
    implementation("org.springframework.cloud:spring-cloud-starter-gateway-server-webflux")
    implementation("org.springframework.cloud:spring-cloud-starter-circuitbreaker-reactor-resilience4j")

    implementation("com.auth0:java-jwt:4.4.0")

    // Boot 4 renamed the spring-grpc starters: the org.springframework.grpc
    // artifacts stop at 1.0.3, and Boot 4 manages
    // org.springframework.boot:spring-boot-starter-grpc-client instead (which
    // pulls spring-grpc-core 1.1.2, where GrpcService and friends still live).
    implementation("org.springframework.boot:spring-boot-starter-grpc-client")

    // Versions left to Boot 4.2.1's BOM (lombok 1.18.48): the 1.18.42 pin here
    // existed because Boot 3.4.1's 1.18.36 broke annotation processing on JDK 25
    // with NoSuchFieldException: TypeTag :: UNKNOWN. 1.18.48 is the version the
    // BOM now manages and it has that JDK 25 support.
    compileOnly("org.projectlombok:lombok")
    annotationProcessor("org.projectlombok:lombok")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    // Boot 4 split the test slices out of spring-boot-test-autoconfigure into per-technology
    // modules (@WebFluxTest moved to spring-boot-webflux-test, @AutoConfigureWebTestClient to
    // spring-boot-webtestclient) and starter-test no longer pulls them. The webflux slice
    // starter brings reactor-test with it, so that no longer needs its own line.
    testImplementation("org.springframework.boot:spring-boot-starter-webflux-test")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

dependencyManagement {
    imports {
        mavenBom("org.springframework.cloud:spring-cloud-dependencies:${property("springCloudVersion")}")
    }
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
