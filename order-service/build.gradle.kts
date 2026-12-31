plugins {
    java
    jacoco
    id("org.springframework.boot") version "4.2.1"
    id("io.spring.dependency-management") version "1.1.7"
}

group = "com.example.saga"
version = "1.0.0"

springBoot {
    mainClass.set("com.example.saga.order.OrderServiceApplication")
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
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("io.micrometer:micrometer-registry-prometheus")
    implementation("io.micrometer:micrometer-tracing-bridge-otel")
    implementation("io.opentelemetry:opentelemetry-exporter-otlp")
    implementation("org.jspecify:jspecify:1.0.1")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-web")
    // Boot 4 moved the Kafka autoconfiguration out of spring-boot-autoconfigure into its
    // own spring-boot-kafka module, and Flyway's into spring-boot-flyway (both BOM-managed
    // via the starter): without the starter, bare spring-kafka provides no KafkaTemplate
    // bean and FlywayAutoConfiguration is never registered, so the @DataJpaTest slice's
    // H2 ends up empty (ddl-auto: none, schema comes from db/migration only).
    implementation("org.springframework.boot:spring-boot-starter-kafka")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("io.projectreactor:reactor-core")

    runtimeOnly("com.h2database:h2")
    runtimeOnly("org.postgresql:postgresql")
    runtimeOnly("org.flywaydb:flyway-database-postgresql")

    // Version left to Boot 4.2.1's BOM (lombok 1.18.48): the 1.18.42 pin
    // existed because Boot 3.4.1's 1.18.36 predates JDK 25 javac-internals
    // support and fails annotation processing with NoSuchFieldException: TypeTag
    // :: UNKNOWN.
    compileOnly("org.projectlombok:lombok")
    annotationProcessor("org.projectlombok:lombok")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    // Boot 4 split the test slices out of spring-boot-test-autoconfigure into per-technology
    // modules (@WebMvcTest moved to spring-boot-webmvc-test, @DataJpaTest to
    // spring-boot-data-jpa-test) and starter-test no longer pulls them, so each slice the
    // tests actually use is now declared explicitly.
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-starter-data-jpa-test")
    testImplementation("org.springframework.kafka:spring-kafka-test")
    testImplementation("io.projectreactor:reactor-test")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

jacoco {
    toolVersion = "0.8.13"
}

tasks.withType<Test> {
    finalizedBy(tasks.jacocoTestReport)
}

tasks.jacocoTestReport {
    reports.xml.required.set(true)
}


// Opt-in (pass -Pnullaway, ideally on a JDK 21 toolchain): runs ErrorProne + NullAway.
if (project.hasProperty("nullaway")) {
    java {
        toolchain {
            languageVersion = JavaLanguageVersion.of(21)
        }
    }
    dependencies {
        annotationProcessor("com.google.errorprone:error_prone_core:2.43.0")
        annotationProcessor("com.uber.nullaway:nullaway:0.14.3")
    }
    tasks.named<JavaCompile>("compileJava") {
        options.isFork = true
        options.forkOptions.jvmArgs!!.add("--add-exports=jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED")
        options.forkOptions.jvmArgs!!.add("--add-exports=jdk.compiler/com.sun.tools.javac.code=ALL-UNNAMED")
        options.forkOptions.jvmArgs!!.add("--add-exports=jdk.compiler/com.sun.tools.javac.comp=ALL-UNNAMED")
        options.forkOptions.jvmArgs!!.add("--add-exports=jdk.compiler/com.sun.tools.javac.file=ALL-UNNAMED")
        options.forkOptions.jvmArgs!!.add("--add-exports=jdk.compiler/com.sun.tools.javac.main=ALL-UNNAMED")
        options.forkOptions.jvmArgs!!.add("--add-exports=jdk.compiler/com.sun.tools.javac.model=ALL-UNNAMED")
        options.forkOptions.jvmArgs!!.add("--add-exports=jdk.compiler/com.sun.tools.javac.parser=ALL-UNNAMED")
        options.forkOptions.jvmArgs!!.add("--add-exports=jdk.compiler/com.sun.tools.javac.processing=ALL-UNNAMED")
        options.forkOptions.jvmArgs!!.add("--add-exports=jdk.compiler/com.sun.tools.javac.tree=ALL-UNNAMED")
        options.forkOptions.jvmArgs!!.add("--add-exports=jdk.compiler/com.sun.tools.javac.util=ALL-UNNAMED")
        options.forkOptions.jvmArgs!!.add("--add-opens=jdk.compiler/com.sun.tools.javac.comp=ALL-UNNAMED")
        options.compilerArgs.addAll(listOf(
            "-XDcompilePolicy=simple",
            "--should-stop=ifError=FLOW",
            "-Xplugin:ErrorProne -Xep:NullAway:WARN -XepOpt:NullAway:AnnotatedPackages=com.example.saga -XepOpt:NullAway:HandleTestAssertionLibraries=false"
        ))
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
