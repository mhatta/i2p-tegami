// tegami-dht: the S/Kademlia DHT (spec 6.3, 6.4, 7.7, 8.2, 9.5, 9.6).
//
// - RoutingTable: k-buckets and the sibling list, ported from I2P-Bote.
// - NodeLookup: the iterative closest-nodes lookup with F requests.
// - LocalStorage: what a storage node does with S, Q, Y, D and X.
// - DhtNode: request handling, store/retrieve/delete for the mail layer,
//   bootstrap, bucket refresh, replication and expiry.
//
// Pure Java on top of tegami-transport: no I2P library is needed, so the
// whole DHT runs on the simulated network.

description = "I2P-Tegami DHT: routing table, lookups, storage and replication"

dependencies {
    api(project(":tegami-transport"))

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}
