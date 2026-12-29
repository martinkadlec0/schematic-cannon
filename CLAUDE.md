# Schematic Cannon

Standalone Fabric mod containing only the schematic feature set of Create: schematics, Schematic and Pen, Schematic Table, Schematicannon, their screens/UI, and schematic loading/uploading.

## Code layout (`net.harou.schematiccannon`)
- root: `SchematicCannon` (main entrypoint), `ModConfig`
- `registry/`: blocks, items, block entities, menus, data components
- `schematic/`: schematic item, export, printer, item requirements, server upload handling; `level/`: `SchematicLevel` (detached level the template is placed into); `source/`: `SchematicSource` (where a schematic item's template comes from)
- `cannon/`, `table/`: blocks, block entities, menus, launched items, material checklist
- `network/`: packets (`ServerboundPacket` + `ModPackets`)
- `foundation/`: `SyncedBlockEntity`, `BlockEntityMenu`, `FilteredSlot`, `MenuOpenData`
- `util/`: small helpers taken from Create/Catnip
- `client/`: `SchematicCannonClient` (client entrypoint and event wiring), schematic handler/renderer/transformation, Schematic and Pen handler, upload loader, cannon renderer; `tools/`, `screen/`, `gui/` (+ `widget/`), `outline/`, `render/`
- `mixin/`: `MouseHandlerMixin`, `KeyboardHandlerMixin`

## Build
- `./gradlew build` (unobfuscated `net.fabricmc.fabric-loom` 1.17, Gradle 9.5, Java 25, Fabric Loader >= 0.19.3). The access widener uses the `classTweaker v1 official` header.
- This repository is public: nothing in it refers to files or folders outside it (sibling projects, absolute paths).
- Global rules from the user's CLAUDE.md apply (git read-only, no runClient, no tests unless asked, ask before downloads).
