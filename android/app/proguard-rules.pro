# The source is public: names stay, so that a stack trace in a report can be read.
-dontobfuscate

# I2P's library finds some of its classes and constructors by name (SDSCache, NamingService,
# I2PSessionImpl), which R8 cannot see: without this they are gone, or fail only when used.
-keep class net.i2p.** { *; }

# Only for host names in the certificates of HTTPS servers, which the app never asks.
-dontwarn javax.naming.**
