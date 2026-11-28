# autoedit

Blockfight utility mod for Ornithe 1.8.9 (Feather mappings, Java 25).

## Usage

Toggle with `/autoedit` in chat. Choose targets with `/autoedit targets [players] [passive] [mobs] [all]`
(default: players; `/autoedit targets` alone shows the current choice). While active:

1. Hold attack with a **sword** on a **wool** block. Right before the first dig, the mod swaps to **shears**.
2. When the block breaks, if your crosshair can already hit an opponent it hits it without moving the camera.
   Otherwise it aims at a spot on them that is in reach and not behind blocks, hits, and rotates back.
   Nobody in reach or in line of sight means no aiming and no hit.
3. The block is placed back against a visible face within reach, and the sword is selected again.
4. Releasing attack at any point returns to the sword. Keep holding and the cycle repeats.

Requirements: shears in the hotbar, wool (preferably the same colour) in the hotbar to place back.

## Build

```
./gradlew build
```

The mod jar is `build/libs/autoedit-<version>+mc1.8.9.jar`.
