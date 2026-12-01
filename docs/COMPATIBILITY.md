# Compatibility

Minecraft 26.1.2 · NeoForge · Connector 3.0.0-beta.7+26.1.2

| Mod | Version | Status |
| --- | --- | --- |
| Farmer's Delight Refabricated | 26.1-3.6.26 | No patch required in the tested Connector/ENF configuration. |
| Farmer's Delight Refabricated | 26.1-3.6.28, 26.1-3.6.30 (including `+refabricated` suffix) | Experimental Launchpad routing patch; offline tests pass, game validation pending. |

The built-in patch changes only `custom.launchpad:compatible` to `false` in a cached copy of the targeted FDR JAR, allowing Connector to transform it. Other versions are left unchanged. The earlier dedicated-server test used a manually modified FDR JAR, not Agricultural Connector itself.

## Not yet supported

| Mod | Status |
| --- | --- |
| My Nether's Delight Refabricated | Native FD adaptation and Strider compatibility pending. |
| Delightful | Loot mixin adaptation pending. |
| Hearth & Harvest | Loot mixin adaptation pending. |
| Native Farmer's Delight ports | No validated addon API mapping. |

Minecraft 26.1, 26.1.1, 26.2 and 26.3 are outside the current target. Easy Villagers, Easy Nether Farmers, Easy Farmer's Delight and Polymorphic Delight are not dependencies.

## Local profile configuration

For development only. One explicitly selected profile per launch; use exact original JARs and a single FD provider in `mods/`. No verified mappings are included for the unsupported mods above.

| Properties | Description |
| --- | --- |
| `schema` | `1` |
| `addon.id`, `addon.version`, `addon.sha256`, `provider.sha256` | Exact addon identity and lowercase SHA-256 hashes of the original JARs. Accepted addon IDs: `mynethersdelight`, `delightful`, `hearthandharvest`, `hearth_and_harvest`. |
| `redirect.count`, `mixin.count` | Rule counts, 0–128 each; at least one rule is required. `mixin.count` is optional. |
| `redirect.N.class`, `redirect.N.sha256`, `redirect.N.expected` | Original class entry, SHA-256 and expected symbolic reference count. |
| `redirect.N.from.tag`, `redirect.N.to.tag` | Both `9` (field reference). |
| `redirect.N.from.owner`, `.name`, `.descriptor` and matching `redirect.N.to.*` | Exact JVM field references; internal owner names use `/`. Descriptors must match. Destination must be a public static field in the FD provider; only direct `GETSTATIC` reads are accepted. |
| `mixin.N.class`, `mixin.N.sha256`, `mixin.N.handler`, `mixin.N.handlerDescriptor`, `mixin.N.selector`, `mixin.N.from`, `mixin.N.to`, `mixin.N.expected` | Exact class entry/hash, handler signature, selector (`method` or `at.target`), old/new selector and expected match count. |
| `dependency.from`, `provider.version` | Optional pair for native FD dependency adaptation; requires a field redirect and an exact native provider version. |

Rule indices start at 1. Hashes and expected counts must match; failures reject the transaction. Selector rewriting does not validate injection semantics or adapt handler signatures. Successful archive preparation is not evidence of in-game compatibility.
