# FarmBot — Fabric 1.21.4

Port of the supplied FarmBot source to Minecraft 1.21.4.

## Build on GitHub
Upload the **contents** of this folder to the root of your GitHub repository. Keep `.github/workflows/build.yml` in place.
Then open **Actions** and run **Build FarmBot - Fabric 1.21.4**. When the run succeeds, download the `FarmBot-Fabric-1.21.4` artifact.

## Requirements
- Minecraft 1.21.4
- Java 21
- Fabric Loader 0.16.9 or newer
- Fabric API for Minecraft 1.21.4

## Controls
- Press `V` to open the statistics screen.
- `/set 1` ... `/set 4` to mark field corners.
- `/farmbot chest` while looking at a chest or barrel.
- `/farmbot start`, `/farmbot stop`, `/farmbot status`
- `/plug` harvest only; `/seed` plant only.

This is a source port and GitHub build setup; successful compilation still needs to be confirmed by running the workflow.
