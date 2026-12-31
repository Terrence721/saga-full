plugins {
    `java-library`
    jacoco
    id("com.google.protobuf") version "0.10.0"
    // Dependency management only - no Spring Boot plugin. This module has no Boot
    // application to build, but it still needs Boot's BOM so the test/grpc versions it
    // publishes match what the 6 Boot modules resolve, instead of a hand-maintained copy
    // of them that drifts on every Boot upgrade.
    id("io.spring.dependency-management") version "1.1.7"
}

dependencyManagement {
    imports {
        mavenBom("org.springframework.boot:spring-boot-dependencies:4.2.1")
    }
}

group = "com.example.saga"
version = "1.0.0"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

repositories {
    mavenCentral()
}

// Only the grpc/protoc toolchain binaries and protobuf-java are pinned below;
// everything else (grpc-protobuf/stub, junit-jupiter, assertj, jspecify, ...)
// is versionless so it tracks the Spring Boot BOM imported above.
val protocVersion = "4.36.2"
val grpcGenJavaVersion = "1.85.1"

dependencies {
    api("io.grpc:grpc-protobuf")
    api("io.grpc:grpc-stub")
    api("com.google.protobuf:protobuf-java")

    // grpc-java's generated code still annotates with @javax.annotation.Generated,
    // which was removed from the JDK itself when Java EE modules dropped out in
    // JDK 11. compileOnly is enough: the annotation has source retention, so it's
    // never needed at runtime.
    compileOnly("javax.annotation:javax.annotation-api:1.3.2")

    testImplementation("org.jspecify:jspecify")
    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation("org.assertj:assertj-core")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    jvmArgumentProviders.add(object : CommandLineArgumentProvider {
        override fun asArguments(): Iterable<String> {
            val jar = project.configurations.testRuntimeClasspath.get()
                .resolve().firstOrNull { it.name.startsWith("mockito-core") }
            return if (jar != null) listOf("-javaagent:${jar.absolutePath}") else emptyList()
        }
    })
}

protobuf {
    protoc {
        artifact = "com.google.protobuf:protoc:$protocVersion"
    }
    plugins {
        create("grpc") {
            artifact = "io.grpc:protoc-gen-grpc-java:$grpcGenJavaVersion"
        }
    }
    generateProtoTasks {
        all().forEach {
            it.plugins {
                create("grpc")
            }
        }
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
    }
    // protoc-gen-grpc-java writes IdentityWrapper subclasses that hold only a MethodDescriptor
    // and a service name (bindableService, methods, getServiceDescriptor, ...). Nothing in them
    // comes from user.proto except the names, so they inflate the denominator without telling us
    // anything about this repo. The generated message classes stay counted on purpose: the
    // round-trip tests in src/test do run through their builders, and that coverage is what
    // caught the protobuf-java runtime downgrade described in docs/architecture.md.
    classDirectories.setFrom(
        classDirectories.files.map {
            fileTree(it) {
                exclude("**/UserIdentityServiceGrpc*")
            }
        }
    )
}


