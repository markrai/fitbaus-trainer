import java.security.MessageDigest
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
}

kotlin {
    explicitApi()
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_1_8)
        allWarningsAsErrors.set(true)
    }
}

sourceSets.named("test") {
    resources.srcDir(rootProject.file("../../../test-fixtures/native-workouts/heart-rate/v1"))
    resources.srcDir(rootProject.file("../../../test-fixtures/native-workouts/guidance/v1"))
    resources.srcDir(rootProject.file("../../../test-fixtures/native-workouts/response/v1"))
    resources.srcDir(rootProject.file("../../../test-fixtures/native-workouts/fitness"))
    resources.srcDir(rootProject.file("../../../test-fixtures/native-workouts/vo2"))
}

dependencies {
    testImplementation("org.junit.jupiter:junit-jupiter:5.10.1")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.10.1")
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}

val catalogSource = rootProject.file("../../../data.json")
val aerobicSource = rootProject.file("../native-workout-aerobic.json")
val generatedCatalog = file("src/main/resources/fitbaus/workout/catalog-v1.tsv")
tasks.named("processResources") {
    inputs.file(catalogSource)
    inputs.file(aerobicSource)
    inputs.file(generatedCatalog)
    doFirst {
        val normalized = catalogSource.readText(Charsets.UTF_8).replace("\r\n", "\n") + "\n" +
            aerobicSource.readText(Charsets.UTF_8).replace("\r\n", "\n")
        val digest = MessageDigest.getInstance("SHA-256").digest(normalized.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val header = generatedCatalog.useLines { lines -> lines.first().split('\t') }
        check(header == listOf("FITBAUS_NATIVE_CATALOG", "1", "legacy-hr-target-resolver", "1", digest)) {
            "Native workout catalog is stale or unsupported; run npm run generate:native-workout-catalog"
        }
    }
}
