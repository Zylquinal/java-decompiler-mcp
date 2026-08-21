dependencies {
    implementation(project(":common"))
    implementation("org.vineflower:vineflower:1.12.0")
    runtimeOnly("org.slf4j:slf4j-simple:2.0.17")
}

application {
    mainClass = "com.zylquinal.decompiler.vineflower.VineflowerWorker"
}
