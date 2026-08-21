dependencies {
    implementation(project(":common"))
    implementation(platform("io.modelcontextprotocol.sdk:mcp-bom:2.0.1"))
    implementation("io.modelcontextprotocol.sdk:mcp")
    implementation("org.apache.tomcat.embed:tomcat-embed-core:11.0.6")
    runtimeOnly("org.slf4j:slf4j-simple:2.0.17")
}

application {
    mainClass = "com.zylquinal.decompiler.host.Main"
}

tasks.named<JavaExec>("run") {
    standardInput = System.`in`
}
