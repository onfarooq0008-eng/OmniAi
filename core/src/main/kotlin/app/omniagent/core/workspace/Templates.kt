package app.omniagent.core.workspace

enum class ProjectKind(val id: String, val label: String) {
    WEBSITE("website", "Website"),
    WEB_APP("web-app", "Web application"),
    ANDROID("android", "Android app"),
    GAME("game", "Game"),
    PYTHON("python", "Python project"),
    NODE("node", "Node.js project"),
    OTHER("other", "Other");

    companion object {
        fun fromId(id: String?): ProjectKind = values().firstOrNull { it.id == id } ?: OTHER
    }
}

/** Starter files. Templates are plain text; nothing is run. `§` stands for a literal dollar sign. */
object Templates {
    val ids = listOf("web-static", "android-compose", "python", "node")

    fun forKind(kind: ProjectKind): String? = when (kind) {
        ProjectKind.WEBSITE, ProjectKind.WEB_APP, ProjectKind.GAME -> "web-static"
        ProjectKind.ANDROID -> "android-compose"
        ProjectKind.PYTHON -> "python"
        ProjectKind.NODE -> "node"
        ProjectKind.OTHER -> null
    }

    fun files(template: String, name: String, packageName: String? = null): Map<String, String> {
        val safeName = name.trim().ifEmpty { "My Project" }
        return when (template) {
            "web-static" -> webStatic(safeName)
            "android-compose" -> androidCompose(safeName, sanitizePackage(packageName, safeName))
            "python" -> python(safeName)
            "node" -> node(safeName)
            else -> throw WorkspaceException("Unknown template '$template'. Available: ${ids.joinToString()}")
        }.mapValues { it.value.replace('§', '$') }
    }

    fun sanitizePackage(pkg: String?, name: String): String {
        val raw = pkg?.trim().orEmpty().ifEmpty { "com.example." + name.lowercase().filter { it.isLetterOrDigit() }.ifEmpty { "app" } }
        val parts = raw.split('.').map { p -> p.lowercase().filter { it.isLetterOrDigit() || it == '_' }.let { if (it.isEmpty() || it[0].isDigit()) "a$it" else it } }
        val result = parts.joinToString(".")
        return if (parts.size < 2) "com.example.$result" else result
    }

    private fun slug(name: String) = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "project" }
    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    private fun ktEsc(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$")

    private fun webStatic(name: String) = linkedMapOf(
        "index.html" to """<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>${esc(name)}</title>
  <link rel="stylesheet" href="style.css">
</head>
<body>
  <main>
    <h1>${esc(name)}</h1>
    <p>Edit these files or ask the agent to build your site.</p>
  </main>
  <script src="script.js"></script>
</body>
</html>
""",
        "style.css" to """* { box-sizing: border-box; }
body { margin: 0; font-family: system-ui, sans-serif; line-height: 1.5; background: #0f1115; color: #e8eaed; }
main { max-width: 720px; margin: 0 auto; padding: 48px 20px; }
""",
        "script.js" to "console.log('Site loaded');\n",
    )

    private fun python(name: String) = linkedMapOf(
        "main.py" to "def main():\n    print(\"Hello from ${name.replace("\"", "")}\")\n\n\nif __name__ == \"__main__\":\n    main()\n",
        "requirements.txt" to "",
        "README.md" to "# $name\n\nRun locally with `python main.py`. (OmniAgent never runs code on your phone.)\n",
        ".gitignore" to "__pycache__/\n.venv/\n*.pyc\n",
    )

    private fun node(name: String) = linkedMapOf(
        "package.json" to "{\n  \"name\": \"${slug(name)}\",\n  \"version\": \"1.0.0\",\n  \"private\": true,\n  \"main\": \"index.js\",\n  \"scripts\": { \"start\": \"node index.js\" }\n}\n",
        "index.js" to "console.log('Hello from ${slug(name)}');\n",
        "README.md" to "# $name\n\nRun locally with `npm start`. (OmniAgent never runs code on your phone.)\n",
        ".gitignore" to "node_modules/\n",
    )

    private fun androidCompose(name: String, pkg: String): Map<String, String> {
        val pkgPath = pkg.replace('.', '/')
        return linkedMapOf(
            "settings.gradle.kts" to """pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "${ktEsc(name)}"
include(":app")
""",
            "build.gradle.kts" to """plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
}
""",
            "gradle.properties" to """org.gradle.jvmargs=-Xmx2g -Dfile.encoding=UTF-8
android.useAndroidX=true
kotlin.code.style=official
""",
            "gradle/libs.versions.toml" to """[versions]
agp = "8.13.2"
kotlin = "2.3.0"
composeBom = "2025.12.01"
activityCompose = "1.10.1"
coreKtx = "1.16.0"

[libraries]
androidx-core-ktx = { module = "androidx.core:core-ktx", version.ref = "coreKtx" }
androidx-activity-compose = { module = "androidx.activity:activity-compose", version.ref = "activityCompose" }
androidx-compose-bom = { module = "androidx.compose:compose-bom", version.ref = "composeBom" }
androidx-compose-ui = { module = "androidx.compose.ui:ui" }
androidx-compose-material3 = { module = "androidx.compose.material3:material3" }
androidx-compose-ui-tooling-preview = { module = "androidx.compose.ui:ui-tooling-preview" }

[plugins]
android-application = { id = "com.android.application", version.ref = "agp" }
kotlin-android = { id = "org.jetbrains.kotlin.android", version.ref = "kotlin" }
kotlin-compose = { id = "org.jetbrains.kotlin.plugin.compose", version.ref = "kotlin" }
""",
            "app/build.gradle.kts" to """plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "$pkg"
    compileSdk = 36

    defaultConfig {
        applicationId = "$pkg"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui.tooling.preview)
}
""",
            "app/src/main/AndroidManifest.xml" to """<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <application
        android:allowBackup="false"
        android:label="@string/app_name"
        android:theme="@style/Theme.App">
        <activity
            android:name=".MainActivity"
            android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>
""",
            "app/src/main/res/values/strings.xml" to """<?xml version="1.0" encoding="utf-8"?>
<resources>
    <string name="app_name">${esc(name)}</string>
</resources>
""",
            "app/src/main/res/values/themes.xml" to """<?xml version="1.0" encoding="utf-8"?>
<resources>
    <style name="Theme.App" parent="android:Theme.Material.Light.NoActionBar" />
</resources>
""",
            "app/src/main/java/$pkgPath/MainActivity.kt" to """package $pkg

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        Text("Hello, ${ktEsc(name)}!")
                    }
                }
            }
        }
    }
}
""",
            ".github/workflows/android-debug.yml" to """name: Android debug APK

on:
  push:
    branches: [main]
  pull_request:
  workflow_dispatch:

jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: '17'
      - uses: gradle/actions/setup-gradle@v4
        with:
          gradle-version: '8.14.3'
      - name: Build debug APK
        run: gradle assembleDebug --stacktrace
      - uses: actions/upload-artifact@v4
        with:
          name: app-debug-apk
          path: app/build/outputs/apk/debug/*.apk
""",
            ".gitignore" to "*.iml\n.gradle/\nbuild/\nlocal.properties\n.idea/\n*.jks\n*.keystore\n",
            "README.md" to "# ${name}\n\nAndroid (Jetpack Compose) project. Build it with the included GitHub Actions workflow (`Android debug APK`) or open it in Android Studio.\n",
        )
    }
}
