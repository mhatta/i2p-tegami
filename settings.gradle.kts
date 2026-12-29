rootProject.name = "i2p-tegami"

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        mavenCentral()
    }
}

include("tegami-crypto")
include("tegami-protocol")
include("tegami-transport")
include("tegami-dht")
include("tegami-core")
include("tegami-client")
include("tegami-mailserver")
include("tegami-engine")
include("tegami-daemon")
include("tegami-plugin")
include("tegami-mail")
include("tegami-echo")
include("tegami-testvectors")
