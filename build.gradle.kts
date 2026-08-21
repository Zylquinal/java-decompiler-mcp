plugins {
    java
}

allprojects {
    group = "com.zylquinal"
    version = "0.1.0"

    repositories {
        mavenCentral()
        maven { url = uri("https://www.jetbrains.com/intellij-repository/releases") }
    }
}

subprojects {
    apply(plugin = "java-library")
    apply(plugin = "application")

    java {
        toolchain {
            languageVersion = JavaLanguageVersion.of(21)
        }
    }

    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        options.release = 21
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
    }

    tasks.withType<JavaExec>().configureEach {
        systemProperty("java-decompiler-mcp.version", project.version.toString())
    }

    dependencies {
        testImplementation(platform("org.junit:junit-bom:5.12.2"))
        testImplementation("org.junit.jupiter:junit-jupiter")
        testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    }
}

tasks.register("installAll") {
    dependsOn(":vineflower-worker:installDist", ":fernflower-worker:installDist", ":host:installDist")
    doLast {
        copy {
            from(project(":vineflower-worker").layout.buildDirectory.dir("install/vineflower-worker"))
            into(project(":host").layout.buildDirectory.dir("install/host/workers/vineflower-worker"))
        }
        copy {
            from(project(":fernflower-worker").layout.buildDirectory.dir("install/fernflower-worker"))
            into(project(":host").layout.buildDirectory.dir("install/host/workers/fernflower-worker"))
        }
    }
}
