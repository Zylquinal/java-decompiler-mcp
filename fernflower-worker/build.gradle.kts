dependencies {
    implementation(project(":common"))
    implementation("com.jetbrains.intellij.java:java-decompiler-engine:253.31033.145")
    runtimeOnly("org.slf4j:slf4j-simple:2.0.17")
}

application {
    mainClass = "com.zylquinal.decompiler.fernflower.FernflowerWorker"
}
