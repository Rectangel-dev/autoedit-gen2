# autoedit

Blockfight utility mod for Ornithe 1.8.9 (Feather mappings, Java 25).

## Usage

Toggle with `/autoedit` in chat. While active:

1. Hold attack with a **sword** on a **wool** block. Right before the first dig, the mod swaps to **shears**.
2. When the block breaks, if your crosshair can already hit a target it hits it without moving the camera.
   Otherwise it flicks to a spot on the target that is in reach and not behind blocks, hits, and flicks back.
   Nobody in reach or in line of sight means no aiming and no hit.
3. The block is placed back against a visible face within reach, and the sword is selected again.
4. Releasing attack at any point returns to the sword. Keep holding and the cycle repeats.

Requirements: shears in the hotbar, wool (preferably the same colour) in the hotbar to place back.

## Commands

| Command | Effect |
| --- | --- |
| `/autoedit` | Toggle the mod on or off. |
| `/autoedit targets` | Show which target categories are enabled. |
| `/autoedit targets [players] [passive] [mobs] [all]` | Set exactly those categories. Default: `players`. |
| `/autoedit speed` | Show the current flick speed. |
| `/autoedit speed <degrees per tick \| max>` | Set the flick speed, 1 to 360. `max` (default) is instant. |

Target categories:

- `players`: other players (spectators excluded).
- `passive`: animals, villagers, golems, bats and squid.
- `mobs`: hostile mobs (anything implementing `Monster`).

Armor stands are never targeted.

## Build

```
./gradlew build
```

You can also use the workflow.

The mod jar is `build/libs/autoedit-<version>+mc1.8.9.jar`.
