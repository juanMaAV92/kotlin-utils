plugins {
    kotlin("jvm") version "2.4.10"
    id("maven-publish")
    `java-library`
    id("org.jlleitschuh.gradle.ktlint") version "14.2.0"
    id("org.jetbrains.kotlinx.binary-compatibility-validator") version "0.17.0"
}

group = "com.juanmaav"
// CI passes -PreleaseVersion derived from the git tag; local builds use the fallback
version = providers.gradleProperty("releaseVersion").getOrElse("0.3.1")

kotlin {
    explicitApi()
}

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.slf4j:slf4j-api:2.0.17")

    testImplementation(kotlin("test"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    testRuntimeOnly("org.slf4j:slf4j-nop:2.0.17")
}

// BCV 0.17.0 ships ASM 9.6, which cannot read Java 25 classes; drop once BCV brings ASM 9.8 or newer.
configurations.matching { it.name.startsWith("bcv-rt-jvm-cp") }.configureEach {
    resolutionStrategy {
        force("org.ow2.asm:asm:9.8", "org.ow2.asm:asm-tree:9.8")
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_25
    targetCompatibility = JavaVersion.VERSION_25
    withSourcesJar()
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile> {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_25)
    }
}

tasks.test {
    useJUnitPlatform()
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
        }
    }
    repositories {
        maven {
            name = "GitHubPackages"
            url = uri("https://maven.pkg.github.com/juanMaAV92/kotlin-utils")
            credentials {
                username = System.getenv("GITHUB_USERNAME")
                password = System.getenv("GITHUB_TOKEN")
            }
        }
    }
}
