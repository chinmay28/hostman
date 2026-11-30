import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// The scripts the phone runs on hosts are the server's own, kept byte for byte
// (see phone/Scripts.kt); the tests read them out of the Go source to prove it.
tasks.withType<Test>().configureEach {
    systemProperty("hostman.repo", rootProject.projectDir.resolve("../..").canonicalPath)
}

dependencies {
    // Android ships org.json in the platform, so the app gets it for free;
    // only the JVM the tests run on needs the jar.
    compileOnly("org.json:json:20240303")
    // Ed25519 for the phone's own SSH key (MIT licence). Android's platform
    // has no Ed25519 before API 33, and the SSH library uses the same jar.
    implementation("org.bouncycastle:bcprov-jdk18on:1.79")
    // SSH: JSch (mwiede's maintained fork; BSD, with ISC/BSD bundled parts). Plain
    // Java, so the phone's SSH is tested here against a real sshd.
    implementation("com.github.mwiede:jsch:0.2.20")
    testImplementation("org.json:json:20240303")
    testImplementation("junit:junit:4.13.2")
}
