plugins { java }
group = "nl.amsterdamumc"
version = "0.1.0"
java { toolchain.languageVersion.set(JavaLanguageVersion.of(25)) }

// Compile against the same QuPath and official OMERO binaries used at runtime.
val app = providers.gradleProperty("qupathAppDir").get()
val omero = providers.gradleProperty("omeroJar").get()
val ice = providers.gradleProperty("omeroIceLibDir").get()
val hcs = providers.gradleProperty("hcsJar").get()
dependencies {
    compileOnly(fileTree(app) { include("*.jar") })
    compileOnly(files(omero, hcs))
    compileOnly(fileTree(ice) { include("*.jar") })
}
tasks.withType<JavaCompile>().configureEach { options.encoding = "UTF-8" }
tasks.jar {
    manifest.attributes("Implementation-Version" to project.version,
        "Automatic-Module-Name" to "nl.amsterdamumc.qupath.extension.ciomero")
    from("LICENSE") { into("META-INF/licenses/ciomero") }
}
