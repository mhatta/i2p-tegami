// tegami-crypto: the PQ1 cipher suite (spec section 5) and the local storage
// cipher (spec section 10). Pure Java with BouncyCastle's lightweight API only,
// so that it runs unchanged on Android. No I2P dependency.

description = "I2P-Tegami cryptographic primitives (suite PQ1)"

dependencies {
    api(libs.bcprov)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}
