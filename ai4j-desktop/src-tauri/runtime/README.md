# Bundled Runtime Resources

This directory is packaged into AI4J Studio as Tauri `bundle.resources`.

Before running `tauri build`, populate this directory using:

- Windows: `pwsh -File scripts/build-jlink-jre.ps1 -CopyCliJar`
- macOS / Linux: `bash scripts/build-jlink-jre.sh --copy-cli-jar`

Expected layout at bundle time:
- `runtime/jre/` — slim `jlink` Java 17+ runtime image (~40 MB)
- `runtime/ai4j-cli.jar` — shaded `ai4j-cli` executable JAR

For updater signing, replace `plugins.updater.pubkey` in `../tauri.conf.json` with the public key generated via `bunx tauri signer generate`, and provide `TAURI_SIGNING_PRIVATE_KEY` (and optional `TAURI_SIGNING_PRIVATE_KEY_PASSWORD`) in GitHub Actions Secrets.
