plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val ciBuildNumber: Int = (System.getenv("GITHUB_RUN_NUMBER") ?: "0").toIntOrNull() ?: 0
val ciRepository: String = System.getenv("GITHUB_REPOSITORY") ?: ""

// Android 5-7 ignores paddingHorizontal/Vertical and layout_marginHorizontal/Vertical (they need
// Android 8). Rewrite them to per-side attributes before resources are compiled so spacing is
// right on older phones too. Runs in CI only; the result is not committed.
val compatLayouts = tasks.register("compatLayouts") {
    doLast {
        val rules = listOf(
            "android:paddingHorizontal" to listOf("android:paddingLeft", "android:paddingRight"),
            "android:paddingVertical" to listOf("android:paddingTop", "android:paddingBottom"),
            "android:layout_marginHorizontal" to listOf("android:layout_marginLeft", "android:layout_marginRight"),
            "android:layout_marginVertical" to listOf("android:layout_marginTop", "android:layout_marginBottom")
        )
        val layoutDir = file("src/main/res/layout")
        layoutDir.listFiles()?.filter { it.extension == "xml" }?.forEach { f ->
            var text = f.readText()
            val before = text
            for ((attr, sides) in rules) {
                val re = Regex(attr + "=\"([^\"]*)\"")
                text = re.replace(text) { m ->
                    sides.joinToString(" ") { side -> side + "=\"" + m.groupValues[1] + "\"" }
                }
            }
            if (text != before) f.writeText(text)
        }
    }
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(compatLayouts) }

android {
    namespace = "com.hmlai.applock"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.hmlai.applock"
        // Android 5.0+ so older Nokia phones can install it (was 26 / Android 8).
        minSdk = 21
        targetSdk = 34
        versionCode = 1 + ciBuildNumber
        versionName = "1.0.$ciBuildNumber"
        buildConfigField("int", "BUILD_NUMBER", "$ciBuildNumber")
        buildConfigField("String", "UPDATE_REPO", "\"$ciRepository\"")
    }

    signingConfigs {
        getByName("debug") {
            storeFile = file("../keystore/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    kotlinOptions {
        jvmTarget = "1.8"
    }

    buildFeatures {
        buildConfig = true
    }
}

dependencies {
    // Lightweight footprint for low-RAM devices (Nokia friendly)
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.json:json:20240303")
}
