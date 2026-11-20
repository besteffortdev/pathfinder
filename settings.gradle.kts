pluginManagement {
    includeBuild("build-logic")
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "pathfinder_vpn"
include(":app")
include(":core:model", ":core:database", ":core:datastore", ":core:designsystem", ":core:secrets", ":core:certs")
include(":config:parsers", ":config:format", ":config:importer", ":config:watcher", ":config:managed")
include(":tunnel:api", ":tunnel:orchestrator", ":tunnel:service", ":tunnel:golib", ":tunnel:transport", ":tunnel:wireguard", ":tunnel:netbird", ":tunnel:tailscale", ":tunnel:zerotier", ":tunnel:openvpn", ":tunnel:ikev2", ":tunnel:openconnect", ":tunnel:packet")
include(":feature:home", ":feature:settings", ":feature:wizard", ":feature:importing", ":feature:splittunnel", ":feature:failover", ":feature:firewall", ":feature:adblock", ":feature:diagnostics")
include(":widget")
include(":tools:testdpc", ":tools:vpnconf")
