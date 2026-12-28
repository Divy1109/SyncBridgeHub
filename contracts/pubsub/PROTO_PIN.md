# Pub/Sub API proto pin

| Field | Value |
|---|---|
| Source | `forcedotcom/pub-sub-api`, file `pubsub_api.proto` |
| Commit | `03d49a9c21c10ca3b55fa7ab30db6ee69250378e` (last change to the file, 30 May 2024) |
| Fetched | 14 Dec 2026, unchanged copy in this folder |
| Java package | `com.salesforce.eventbus.protobuf` (generated at build time by `protobuf-maven-plugin`) |
| Used RPCs | `Subscribe`, `GetSchema`, `GetTopic` (the hub never publishes; `ManagedSubscribe` is Beta and unused, [docs/09 §4](../../docs/09-TECHNOLOGY-STACK.md#4-salesforce-integration)) |

To upgrade: replace the file with a newer commit's copy, update this table, run `./mvnw verify` (the gRPC fake and the listener tests compile against the generated stubs).
