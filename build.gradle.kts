plugins {
    id("com.android.application") version "8.7.3" apply false
    // LiteRT-LM 0.18.x needs Kotlin 2.3+; Room 2.8.4 reads metadata ≤2.3.0 (not 2.4 from 2.3.21).
    id("org.jetbrains.kotlin.android") version "2.3.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.0" apply false
    id("org.jetbrains.kotlin.kapt") version "2.3.0" apply false
}
