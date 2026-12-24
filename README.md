# Exelix

Exelix is a personal vocabulary-learning app. **Android-native APK reconstruction is the primary focus.** Browser/PWA work is paused.

## Recovery facts
- Original APK package: `com.depu.vocabapp`.
- Original source was not recovered. This project is an evidence-based reconstruction, not the original source.
- APK schema evidence informed reconstruction of vocabulary and import-batch models.
- Reconstruction APK application ID: `com.depu.vocabapp.rebuild`, so it can coexist with the original app.
- Do not uninstall or overwrite the original app while testing.

## Native Android features
- Offline Room database.
- Vocabulary add/edit/delete/search with recovered metadata (Bangla meaning, definition, part of speech, examples, synonyms, antonyms, collocations, source, tags).
- **The Word Tree is the default home:** interactive illustrated tree, live branch counts, search, branch navigation, word details, and progress indicators.
- Nested tree branches use slash-separated tags (for example `Politics/Government/Policy`); comma-separated tags can assign a word to multiple branches.
- Related-word navigation connects saved words through shared tags and synonym metadata.
- Revision Garden: due queue with Again/Remembered actions and reconstructed spaced-review intervals.
- Achievement milestones are calculated from the local vocabulary count, mastered words, and study streak.
- Learning analytics include word mastery, daily review activity, recall, and streaks.
- Review queue with Again/Remembered, reconstructed approximate intervals (Again ~10 minutes; remembered 1, 3, 7, 14, 30 days).
- Study history and analytics.
- CSV/TSV import with preview, duplicate detection, delimiter/header mapping, quoted and multiline fields, limits, and validation.
- JSON backup format v2 includes vocabulary, review history, daily goal, and theme. Restore merges vocabulary, maps history to local IDs, skips duplicates, and validates data.
- Version 1 vocabulary-only JSON backups remain supported.
- Markdown vocabulary export/import for the reconstruction's own portable format; Markdown import includes preview and duplicate-safe merge (CI build/tests passed in run #111; not confirmed original-format compatible).

## Word Tree experience
- The illustrated branch map is a functional navigation surface, not a static background image.
- Branch counts and word details are derived from local Room records. Empty libraries show an add-vocabulary path rather than fabricated sample content.
- The current tree uses existing tag data; add hierarchical tags in the word editor to populate deeper levels.
- The dark theme uses the forest palette. Light and system appearance preferences remain available.

## Build and verification
- GitHub Actions workflow: `.github/workflows/android-build.yml`.
- **Build 111 succeeded** (2026-11-27): Android build and unit tests passed for the Markdown importer/exporter feature set; Debug APK, unsigned Release APK, and unsigned AAB generated. Build 103 remains the earlier backup-v2 baseline.
- Backup v2 changes merged into main via PR #1.
- **Owner-confirmed real-device testing: all tested functionality reported OK** (exact device/build/test evidence not yet recorded).
- Release signing secrets are not configured, so release outputs are unsigned.
- The CI workflow now fails fast on partial/malformed signing configuration and checks keystore password/alias before attempting signed builds; signed artifacts are verified when signing is configured.
- See [release/device QA checklist](docs/RELEASE_QA.md), [repeatable verification matrix](docs/RECONSTRUCTION_VERIFICATION_MATRIX.md), and [roadmap](docs/ROADMAP.md).

## Original APK parity
- Evidence-based gap inventory: [APK parity audit](docs/APK_PARITY_AUDIT.md). APK identifier evidence suggests XLSX import/export, original Markdown compatibility, feed/news sync, batch/tag operations, and reminder workers require further verification or reconstruction. A reconstruction-format Markdown importer/exporter is implemented; exact original behavior is not yet confirmed.

## Browser edition (paused)
`index.html` remains in the repository but is not the current focus.

## Privacy
App vocabulary data is stored locally in the reconstruction database. Cloud sync/accounts are not implemented.

## License
No license has been chosen. Do not assume third-party asset licenses.
