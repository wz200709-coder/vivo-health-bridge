# NOTICE

This repository is a simplified, local-only derivative of **Akari Pulse**
(<https://github.com/yoruuuchan/akari-pulse>).

- Upstream Akari Pulse is distributed under the **GNU Affero General Public License v3.0**.
  A copy of that license text is included as `LICENSE` (verbatim, from the upstream source snapshot).
- Changes from upstream: removed the network relay / MCP service / RPC transport / closed-source AAR;
  kept only the on-device flow that reads vivo Health private providers and writes to the local
  Health Connect. Added a simple Compose status UI, an hourly WorkManager sync with a local
  deduplication ledger, a vivo private-permission bootstrap script, and the app icon.
- This project is **not** affiliated with, endorsed by, or sponsored by vivo or by the
  Akari Pulse authors. The proprietary vivo provider names and permissions are used for
  interoperability with the owner's own device only; they may change or stop working at any time.
- Third-party libraries used by this project (AndroidX, Kotlin, kotlinx.serialization,
  Gradle, etc.) remain under their own licenses (predominantly Apache-2.0).
