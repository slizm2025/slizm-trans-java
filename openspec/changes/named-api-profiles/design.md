## Context

See `proposal.md` for the motivation and user-visible scope. The current application stores API URL and model settings in `TranslationSettings`, while the single API Key is supplied by a `SecretStore`; `AppModel` constructs the translation and connection-testing services from those two values. The settings view is FXML-driven and currently exposes one permanently expanded API section.

## Goals / Non-Goals

**Goals:**

- Represent named API endpoint/credential pairs with stable identity and an explicit active profile.
- Preserve existing installations through an automatic single-profile migration.
- Keep API Keys encrypted/protected by the existing platform-specific secret storage path.
- Make profile switching atomic from the user's perspective: persistence, connection testing, and subsequent translation use the same selected profile.
- Render profile details as collapsible sections without duplicating every profile's secret field in the always-visible layout.
- Keep model, language, prompt, output, hotkey, and history settings independent from profile selection.

**Non-Goals:**

- No synchronization, import/export, cloud backup, or sharing of profiles.
- No change to the translation request protocol or model-selection semantics.
- No plaintext API Key migration into `settings.json`.
- No requirement to preserve a deleted profile's credential for undo.

## Decisions

### 1. Store profile metadata in settings and credentials in one protected profile-key record

Add a profile collection and active-profile identifier to the persisted settings model. A profile contains a stable id, display name, and API base URL; the API Key is addressed by profile id and stored through an extended secret-store API.

The default Windows implementation will encrypt a JSON object mapping profile ids to API Keys with DPAPI and write the encrypted payload to the existing secret path. The non-Windows development store will use the same logical map behind its existing file-based protection. The loader will recognize the legacy single-string payload as the old API Key and associate it with the migrated profile before writing the new map format.

This keeps secrets out of ordinary settings JSON and avoids one file per profile. A plain `Map<String, String>` added to the settings model is rejected because it would make the security boundary easy to violate during serialization.

### 2. Use stable generated profile ids, not display names, as references

Profile names are user-facing and editable, so the active selection and secret map will use stable generated ids. Names are trimmed and unique case-insensitively (or by the same normalized comparison used by validation); changing a name does not orphan a credential or change which profile is active.

A deterministic migration id is used for the first legacy profile so a repeated load/save cycle cannot create duplicates.

### 3. Keep the current runtime model, but resolve endpoint/key through the active profile

`AppModel` will resolve the active profile to a runtime `TranslationSettings` copy plus its credential when constructing `TranslationService` and `ConnectionTester`. `TranslationSettings` can retain the resolved base URL for request building, while profile metadata owns the selectable URL/key pair. Saving the settings will validate the candidate profile collection, persist metadata and credentials, update the active id, and then rebuild services together.

Connection testing will receive the selected profile explicitly from the controller/model rather than reading stale text fields. A failed save must leave the existing active service and persisted state unchanged.

### 4. Use an Accordion-backed profile editor with one active editing buffer

The settings view will replace the fixed URL/Key fields with:

- a profile selector and an `新增配置` action;
- a dynamically populated `Accordion`/collapsible profile list;
- one profile editor card per profile with name, API URL, masked API Key, save/delete actions, and an active-selection action;
- profile headers that show only name and active state.

The controller will maintain an explicit editable profile buffer. Selecting or expanding a profile loads that profile's values into the buffer; collapsing hides details without deleting state. The current profile is expanded after selection or creation, while unrelated sections are collapsed. Existing non-profile controls remain in the same form and are saved together.

### 5. Migrate lazily but persist atomically

On load, if no profile collection exists, create one profile from the legacy URL and the legacy secret. Keep the legacy fields readable for one compatibility cycle if necessary, but write the profile representation on the next successful save. Settings metadata and the encrypted secret map will be written via temporary files and replacement, with validation performed before either current runtime state is replaced.

If a legacy settings file is malformed, preserve current fallback-to-default behavior and initialize a usable empty/default profile rather than crashing the application.

### 6. Deletion requires an active replacement

The UI will disable or reject deletion when only one profile remains. When deleting the active profile with multiple profiles, choose a deterministic replacement (the next profile in display order, then the previous one), mark it active, save the replacement and remaining credentials, and rebuild runtime state in one operation.

## Risks / Trade-offs

- **[Risk] Existing secret files may contain either a raw legacy key or the new encrypted profile map.** → Detect the payload format during load, associate legacy data with the deterministic migrated id, and write the new format only after successful validation.
- **[Risk] A profile editor can contain unsaved values while the user switches sections.** → Keep an explicit dirty/editor state, warn or require save before switching when values changed, and never silently overwrite the persisted active profile.
- **[Risk] Rebuilding the translation service after selection could briefly use stale credentials.** → Commit metadata, credential map, active id, and runtime service in one model operation; do not mutate the current service until all validation and persistence steps succeed.
- **[Risk] Multiple expanded cards could make the settings page long and expose several secret fields.** → Use one active accordion expansion by default and mask credentials; collapsed headers never contain endpoint or key values.
- **[Risk] Profile deletion can strand a credential if metadata and secret writes diverge.** → Write both representations through temporary files/replacement, and make runtime reload from the committed active profile only after both writes succeed; retain the old files on failure.

## Migration Plan

1. Extend the settings model and secure-store abstraction with profile metadata, active id, and profile-key map support while retaining legacy readers.
2. Load legacy installations into one deterministic default profile and expose it through the new editor.
3. Replace the fixed API fields with the profile selector and collapsible editor while keeping all other settings controls unchanged.
4. Update connection testing, saving, startup loading, quick language updates, and translation-service construction to resolve the active profile.
5. Add model, storage, migration, controller, and JavaFX smoke tests; run the full Maven suite.
6. If rollout must be reverted, keep the legacy reader and continue writing the old single-profile form only after removing all newly created profiles through an explicit migration tool; do not silently discard profile data.

## Open Questions

None. The profile identity, secret-storage boundary, migration behavior, and collapsible interaction semantics are specified for implementation.
