# Agricultural Connector

An independent Sinytra Connector addon for agricultural and culinary Fabric mods running on NeoForge. It adds no gameplay content and leaves original mod JARs unchanged.

## Requirements

- Minecraft 26.1.2 and Java 25.
- NeoForge 26.1.2.126 or .130 (initial test targets).
- Sinytra Connector 3.0.0-beta.7+26.1.2 and its dependencies, including Launchpad 1.10.2 and Forgified Fabric API 0.155.3+26.1.2+3.5.10.

See [compatibility](docs/COMPATIBILITY.md) for patch targets and current limitations.

## Installation

Place the compiled Agricultural Connector JAR and original mods in the instance's `mods` directory. Install only one Farmer's Delight implementation. Generated JARs are stored in `.cache/agriculturalconnector/`; do not install them manually.

This is an experimental release. Test in a disposable instance before using an existing world. The built-in FDR workaround can be disabled with `-Dagriculturalconnector.fdrLaunchpadFix=false`.

## Build

Install JDK 25 and run `build.bat`. The script locates Java, downloads and verifies Gradle 9.2.1 when necessary, and runs the build and regression tests. Output is written to `logs/build.log`, with the previous log retained as `logs/build.previous.log`. Set `AC_NO_PAUSE=1` to disable the terminal pause.

The compiled mod is generated in `build/libs/agricultural-connector-0.1.0-alpha.2-neoforge-26.1.2.jar`. Do not install the sources JAR.

To use a local Connector dependency, put exactly one matching `connector-*-full.jar` in `libs/`, or run `build.bat "-PconnectorJar=C:/path/to/connector-full.jar"`. With JDK 25 and Gradle 9.2.1 installed, `gradle clean build` also works.

## Experimental local profiles

An optional Java properties file can be activated with `-Dagriculturalconnector.localProfile=config/ac-local.properties`. Profiles require exact addon/provider SHA-256 hashes and validated class-level rules. No local profile ships enabled. See the compatibility document for the configuration fields. Remove the JVM argument to disable the profile.
