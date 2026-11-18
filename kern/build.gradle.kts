plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "io.github.veritasx1.liburn.kern"
    compileSdk = 36
    defaultConfig { minSdk = 29 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

android {
    testOptions {
        unitTests.all { t ->
            (project.findProperty("videots") as String?)?.let { t.systemProperty("liburn.videots", it) }
            // card B7: real DVD images (Michelle's from LiBurn) for the reader
            (project.findProperty("dvdisos") as String?)?.let { t.systemProperty("liburn.dvdisos", it) }
        }
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}

// The M1 has only JDK 21: Kotlin builds for Java 17 like the rest.
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
