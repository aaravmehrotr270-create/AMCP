# Third-Party Notices & Runtime Dependencies

## 1. Runtime Mod Dependencies (Server-Side)

Clients require **0 AMCP mods** (`displayTest = "IGNORE_ALL_VERSION"`).
Dedicated and host servers running Minecraft `1.21.1` + NeoForge `>= 21.1` require **3 external public mod jars** alongside `amcp-0.1.0.jar` (`PlayerEngine (AMCP fork)` is bundled inside `amcp-0.1.0.jar` via NeoForge Jar-in-Jar):

| Mod | Distribution | Version Range | License | Notes |
| :--- | :--- | :--- | :--- | :--- |
| **SiliconeDolls** (`silicone_dolls`) | External public jar | `>= 1.0.0` | Upstream mod license | Stock jar (`SiliconeDolls-neoforge-1.21.1-1.0.0.jar`); provides companion body shell. |
| **RollingGate** (`rolling_gate`) | External public jar | `>= 1.1.0+build.51` | Upstream mod license | Provides rolling movement/physics compatibility. |
| **Architectury** (`architectury`) | External public jar | `>= 13.0.8` | GNU LGPL-3.0 | Required runtime library for embedded PlayerEngine. |
| **PlayerEngine (AMCP fork)** (`playerengine`) | **Bundled (Jar-in-Jar)** at `META-INF/jarjar/playerengine-amcp-1.21.1-1.4.0-amcp.1.jar` | `>= 1.21.1-1.4.0-amcp.1` | GNU LGPL-3.0 | Modified fork (Player2 cloud AI outbound network disabled; retains server-side Automatone/Baritone pathfinding and AMCP reliability fixes). Do **not** install upstream PlayerEngine separately. |

## 2. Shaded Libraries Bundled Inside `amcp-0.1.0.jar`

Relocated under `org.amcp.shaded.*` (except `org.sqlite` kept unshaded for JNI lookup):

| Library | Version | License |
| :--- | :--- | :--- |
| **LangChain4j** (`langchain4j`, `langchain4j-open-ai`, `langchain4j-http-client-jdk`) | `1.23.0` | Apache License 2.0 |
| **SQLite JDBC** (`sqlite-jdbc`) | `3.54.1.0` | Apache License 2.0 |
| **Jackson** (`com.fasterxml.jackson.*`, transitive) | Bundled via LangChain4j | Apache License 2.0 |
| **jtokkit** (`com.knuddels.jtokkit.*`, transitive) | Bundled via LangChain4j | MIT License |
| **Apache OpenNLP** (`opennlp.*`, transitive) | Bundled via LangChain4j | Apache License 2.0 |
| **SmallRye Mutiny** (`mutiny.zero.*`, transitive) | Bundled via LangChain4j | Apache License 2.0 |
| **JSpecify** (`org.jspecify.*`, transitive) | Bundled via LangChain4j | Apache License 2.0 |
