/*
 * ZAP add-on build (canonical, for the ZAP Marketplace).
 *
 *   ./gradlew buildZapAddOn     -> build/zapAddOn/bin/insomnia-*.zap
 *   ./gradlew copyZapAddOn      -> also copies the .zap into your ZAP home dir
 *
 * The org.zaproxy.add-on plugin provides the ZAP core API as a compile dependency
 * (do NOT add an org.zaproxy:zap dep yourself) and packages the .zap with the
 * manifest generated from the zapAddOn { } block below.
 *
 * A JDK-only fallback (no Gradle/network-plugin) is build.sh, which downloads the
 * ZAP core jar from Maven Central, compiles, and packages a loadable .zap.
 */
plugins {
    `java-library`
    id("org.zaproxy.add-on") version "0.13.1"
}

description = "Send a captured HTTP message to the Insomnia / Dominator MCP offensive toolkit."

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

repositories {
    mavenCentral()
}

zapAddOn {
    addOnId.set("insomnia")
    addOnName.set("Send to Insomnia (MCP)")
    addOnStatus.set("alpha")
    zapVersion.set("2.16.0")

    manifest {
        author.set("CQR Cybersecurity LLC")
        url.set("https://insom.ai/en/burp-caido-plugins")
        repo.set("https://github.com/CQR-Cybersecurity-LLC/insomnia-proxy-plugins")
        notBeforeVersion.set("2.16.0")
    }
}
