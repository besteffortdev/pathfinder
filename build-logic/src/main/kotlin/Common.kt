import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalog
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.tasks.testing.Test
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.withType

object Sdk {
    const val COMPILE = 37
    const val TARGET = 37
    const val MIN = 30
}

const val ROOT_PACKAGE = "com.example.pathfinder_vpn"

val Project.catalog: VersionCatalog
    get() = extensions.getByType<VersionCatalogsExtension>().named("libs")

fun VersionCatalog.lib(alias: String) = findLibrary(alias).get()

/** JUnit 5 on the JVM for every module. */
fun Project.configureUnitTests() {
    dependencies {
        "testImplementation"(catalog.lib("junit-jupiter"))
        "testImplementation"(catalog.lib("coroutines-test"))
        "testRuntimeOnly"(catalog.lib("junit-platform-launcher"))
    }
    tasks.withType<Test>().configureEach { useJUnitPlatform() }
}
