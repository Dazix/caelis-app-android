---
paths:
  - ".github/**"
  - "app/src/main/AndroidManifest.xml"
  - "app/src/main/res/xml/data_extraction_rules.xml"
  - "app/build.gradle.kts"
  - "app/proguard-rules.pro"
  - "gradle/**"
  - "build.gradle.kts"
  - "settings.gradle.kts"
  - "site/privacy.json"
  - "release-notes/**"
  - "scripts/release_notes.py"
  - "scripts/test_release_notes.py"
  - "scripts/promote_release.py"
  - "scripts/build_release_bundle.sh"
  - "app/src/*/java/com/dazix/caelis/data/horizon/DemTileDownloader.kt"
  - "app/src/*/java/com/dazix/caelis/data/ArCoreSettings.kt"
  - "app/src/*/java/com/dazix/caelis/ar/pose/ArCoreSessionController.kt"
  - "app/src/*/java/com/dazix/caelis/ui/SettingsScreen.kt"
---

# Security, privacy, network isolation and release invariants

Loaded because the files touched decide network access, consent, backup, signing, dependencies or CI. The
invariants are kept in `docs/invariants/security-privacy-and-release.md` (shared with other agents through
`AGENTS.md`); do not undo them.

@../../docs/invariants/security-privacy-and-release.md
