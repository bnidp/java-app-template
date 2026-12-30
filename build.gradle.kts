import com.github.jk1.license.filter.LicenseBundleNormalizer
import net.ltgt.gradle.errorprone.errorprone
import org.springframework.boot.gradle.plugin.SpringBootPlugin

plugins {
    java
    id("org.springframework.boot") version "4.2.1"
    id("com.github.jk1.dependency-license-report") version "3.1.6"
    id("com.diffplug.spotless") version "8.12.0"
    id("net.ltgt.errorprone") version "5.2.0"
}

// Every version, also of what is only used to build, is in gradle.lockfile and buildscript-gradle.lockfile, every
// checksum in gradle/verification-metadata.xml. `mise run lock` writes them.
dependencyLocking { lockAllConfigurations() }

buildscript {
    configurations.classpath { resolutionStrategy.activateDependencyLocking() }
}

repositories { mavenCentral() }

dependencies {
    implementation(platform(SpringBootPlugin.BOM_COORDINATES))
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("io.opentelemetry:opentelemetry-sdk-extension-autoconfigure")
    runtimeOnly("io.micrometer:micrometer-registry-prometheus")
    // With the HTTP client of the JDK instead of a second one.
    runtimeOnly("io.opentelemetry:opentelemetry-exporter-otlp") {
        exclude(module = "opentelemetry-exporter-sender-okhttp")
    }
    runtimeOnly("io.opentelemetry:opentelemetry-exporter-sender-jdk")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")

    errorprone("com.google.errorprone:error_prone_core:2.54.0")
    errorprone("com.uber.nullaway:nullaway:0.14.4")
}

// Without a toolchain: mise.toml and the Containerfile name the JDK.
tasks.withType<JavaCompile>().configureEach {
    options.release = 25
    options.compilerArgs.addAll(listOf("-Xlint:all,-processing,-serial", "-Werror", "-parameters"))
    options.errorprone {
        error("NullAway")
        option("NullAway:OnlyNullMarked", "true")
    }
}

tasks.bootJar { archiveFileName = "app.jar" }

tasks.jar { enabled = false }

// For the Containerfile: a layer that changes only with the dependencies.
tasks.register("downloadDependencies") {
    val needed = files(configurations.annotationProcessor, configurations.compileClasspath, configurations.runtimeClasspath)
    doLast { needed.files }
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "256m"
    testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}

licenseReport {
    configurations = arrayOf("runtimeClasspath")
    filters = arrayOf(LicenseBundleNormalizer())
    allowedLicensesFile = file("gradle/allowed-licenses.json")
}

spotless { java { palantirJavaFormat("2.103.0") } }
