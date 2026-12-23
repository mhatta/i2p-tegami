// tegami-mailserver: the local SMTP and IMAP servers (spec 11), for mail
// programs. Listens on 127.0.0.1 only, with TLS (STARTTLS) before any
// password is sent. Knows nothing of Tegami's mail layer: the application
// provides a MailBackend.

description = "I2P-Tegami local SMTP and IMAP servers for mail programs"

dependencies {
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}
