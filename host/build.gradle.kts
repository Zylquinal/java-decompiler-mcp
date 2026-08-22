dependencies {
    implementation(project(":common"))
    implementation(platform("io.modelcontextprotocol.sdk:mcp-bom:2.0.1"))
    implementation("io.modelcontextprotocol.sdk:mcp")
    implementation("com.google.re2j:re2j:1.8")
    implementation("org.ow2.asm:asm:9.7.1")
    implementation("org.apache.tomcat.embed:tomcat-embed-core:11.0.6")
    runtimeOnly("org.slf4j:slf4j-simple:2.0.17")
}

application {
    mainClass = "com.zylquinal.decompiler.host.Main"
    applicationDefaultJvmArgs = listOf("-Djava-decompiler-mcp.version=${project.version}")
}

tasks.named<JavaExec>("run") {
    standardInput = System.`in`
}

tasks.named<org.gradle.jvm.tasks.Jar>("jar") {
    manifest {
        attributes["Implementation-Title"] = "java-decompiler-mcp"
        attributes["Implementation-Version"] = project.version
    }
}
