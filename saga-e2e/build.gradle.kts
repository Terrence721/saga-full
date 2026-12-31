plugins {
    java
    jacoco
    id("io.spring.dependency-management") version "1.1.7"
}

group = "com.example.saga"
version = "1.0.0"

description = "End-to-end saga tests: four services, one embedded Kafka broker, real cross-service compensation."

// The Spring Boot plugin is deliberately NOT applied here: this module is not a runnable
// application, it is a harness that boots the four real service contexts inside one JVM.
// Applying it would infer a mainClass and produce a bootJar for a module that has none.
dependencyManagement {
    imports {
        mavenBom("org.springframework.boot:spring-boot-dependencies:4.2.1")
    }
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

repositories {
    mavenCentral()
}

dependencies {
    // The saga participants. These resolve to the thin *-plain.jar artifacts the Boot
    // plugin publishes, so the E2E code compiles against the same classes the services run.
    implementation(project(":order-service"))
    implementation(project(":payment-service"))
    implementation(project(":restaurant-service"))
    implementation(project(":reservation-service"))

    // Starters the service modules get from their own Boot plugin. They are not exposed as
    // api dependencies, so the harness has to ask for them again.
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.kafka:spring-kafka")

    // Each service declares H2 as runtimeOnly, which does not propagate to downstream modules.
    runtimeOnly("com.h2database:h2")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.kafka:spring-kafka-test")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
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
