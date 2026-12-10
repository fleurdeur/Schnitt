plugins {
    // versions pinned; only this standalone build uses them
    id("org.jetbrains.kotlin.multiplatform") version "2.1.0" apply false
    id("org.jetbrains.compose") version "1.7.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.0" apply false
}

tasks.register("help") { doLast { println("Schnitt KMP build - see docs/KMP.md") } }
