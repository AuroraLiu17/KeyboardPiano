plugins {
    id("com.android.application") version "8.13.2"
    id("org.jetbrains.kotlin.android") version "2.1.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.20"
}

val generatedAssets = layout.buildDirectory.dir("generated/piano-assets")
val recordingAssets = layout.buildDirectory.dir("generated/recording-assets")
val projectFiles = rootProject.projectDir.parentFile
val pianoAssets = tasks.register<Exec>("preparePianoAssets") {
    val blender = providers.gradleProperty("pianoBlender").orElse("blender")
    val model = projectFiles.resolve("Output/smartype-organ.blend")
    val score = projectFiles.resolve("Output/smartype-elise-score.json")
    val script = projectFiles.resolve("work/build_smartype_native_assets.py")
    inputs.files(model, score, script, projectFiles.resolve("work/build_smartype_lesson.py"),
        projectFiles.resolve("Output/smartype-function-keys/smartype-function-keys.glb"),
        projectFiles.resolve("Output/smartype-function-keys/smartype-function-press.wav"),
        projectFiles.resolve("Output/smartype-function-keys/smartype-metronome-audition.wav"),
        projectFiles.resolve("work/build_smartype_stage.py"),
        projectFiles.resolve("work/build_smartype_wide_cabinet.py"),
        projectFiles.resolve("work/build_smartype_comparison_assets.py"),
        projectFiles.resolve("work/build_smartype_formal_keybed.py"),
        projectFiles.resolve("work/smartype-range-study-score.json"),
        projectFiles.resolve("work/smartype-song-library.json"),
        projectFiles.resolve("work/build_smartype_keyboard_layouts.py"),
        projectFiles.resolve("work/build_smartype_organ.py"),
        projectFiles.resolve("../KeyboardGame/resources/keyboard/keyboard.gltf"),
        projectFiles.resolve("../KeyboardGame/resources/keyboard/keyboard.bin"),
        projectFiles.resolve("../KeyboardGame/typewriter/swan/app/src/main/assets/models/keyboard.glb"))
    outputs.dir(generatedAssets)
    commandLine(blender.get(), "--background", model, "--python-exit-code", "1", "--python",
        script, "--", generatedAssets.get().asFile)
}

val recitalViews = tasks.register<Exec>("prepareRecitalRecordingViews") {
    dependsOn(pianoAssets)
    val blender = providers.gradleProperty("pianoBlender").orElse("blender")
    val scene = projectFiles.resolve("Output/smartype-performance-design/recital-scene.blend")
    val script = projectFiles.resolve("work/build_smartype_recording_views.py")
    val keys = generatedAssets.get().file("keys.json").asFile
    inputs.files(scene, script, keys)
    outputs.dir(recordingAssets)
    commandLine(blender.get(), "--background", scene, "--python-exit-code", "1", "--python", script,
        "--", recordingAssets.get().asFile, keys)
}

android {
    namespace = "com.smartype.piano"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.smartype.piano"
        minSdk = 35
        targetSdk = 35
        versionCode = 59
        versionName = "0.2.57"
        ndk { abiFilters.add("arm64-v8a") }
    }
    sourceSets.getByName("debug") {
        if (projectFiles.resolve("work/build_smartype_native_assets.py").isFile &&
            projectFiles.resolve("../KeyboardGame/resources/keyboard/keyboard.gltf").isFile) {
            assets.srcDir(generatedAssets)
            assets.srcDir(recordingAssets)
            tasks.matching { it.name == "preDebugBuild" }.configureEach { dependsOn(recitalViews) }
        } else {
            assets.srcDir("src/release/assets")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions { jvmTarget = "11" }
    buildFeatures { compose = true }
    androidResources { noCompress += listOf("wav", "flac", "mp3") }
}
androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
    variant.outputs.forEach { it.versionName.set("V1.0.0") }
}

dependencies {
    implementation(platform("com.pico.spatial:bom:6.2.8"))
    implementation("com.pico.spatial.core:core")
    implementation("com.pico.spatial.ui:platform")
    implementation("com.pico.spatial.ui:foundation")
    implementation("com.pico.spatial.ui:design")
    implementation("com.pico.spatial.sense:sense")
    implementation("com.pico.spatial.tracking:tracking")
    implementation("androidx.core:core-ktx:1.13.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
}
configurations.all {
    resolutionStrategy {
        exclude("androidx.compose.ui", "ui")
        exclude("androidx.compose.ui", "ui-graphics")
        exclude("androidx.compose.ui", "ui-text")
        exclude("androidx.compose.foundation", "foundation")
    }
}
