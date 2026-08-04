## Purpose

为需要在多个模型服务、账号或网络环境之间切换的用户提供清晰、可持久化且安全的命名 API 配置组管理能力，同时让设置页面保持紧凑易读。

## ADDED Requirements

### Requirement: Users can manage named API profiles

The system SHALL allow the user to create, edit, rename, save, and delete API profiles. Each profile MUST have a non-blank name and contain an API base URL and API Key. Profile names MUST be unique after trimming, and the system MUST reject duplicate names rather than silently replacing another profile.

#### Scenario: Create and save a profile
- **WHEN** the user enters a unique name, a valid API base URL, and an API Key and chooses to save the profile
- **THEN** the system persists the profile and makes it available in the profile selector without exposing the API Key in ordinary settings data

#### Scenario: Reject invalid or duplicate profile data
- **WHEN** the user tries to save a profile with a blank name, blank API URL, invalid URL scheme, blank API Key, or a name already used by another profile
- **THEN** the system refuses the save, keeps the last valid active configuration, and presents an actionable validation message

#### Scenario: Rename an existing profile
- **WHEN** the user changes a profile name to another unique non-blank name and saves
- **THEN** the system updates the same profile instead of creating a duplicate and preserves its API URL and API Key

### Requirement: Users can choose the active API profile

The system SHALL present the saved profiles in a selector on the configuration page. The selected profile MUST determine the API base URL and API Key used by connection tests and subsequent translations. The active profile selection MUST persist across application restarts.

#### Scenario: Switch the active profile
- **WHEN** the user selects a different saved profile and saves the settings
- **THEN** the system persists that profile as active, rebuilds the translation runtime with that profile's endpoint and credential, and uses it for the next translation

#### Scenario: Active profile remains selected after restart
- **WHEN** the application starts after a profile selection was saved
- **THEN** the configuration page and translation runtime load the same active profile

#### Scenario: Test connection uses the selected profile
- **WHEN** the user chooses to test the connection while a profile is selected
- **THEN** the connection test uses the selected profile's API URL and API Key rather than stale fields from another profile

### Requirement: API credentials remain protected

The system MUST store API Keys through the platform's secure credential mechanism and MUST NOT write API Keys as plain text into the ordinary settings JSON. Each profile's credential MUST be associated with that profile and MUST be removed or made unreachable when the profile is deleted.

#### Scenario: Persist credentials securely
- **WHEN** the user saves multiple profiles
- **THEN** each profile's API Key can be recovered for its profile after restart, while the ordinary settings file contains only non-secret profile metadata

#### Scenario: Delete a profile credential
- **WHEN** the user deletes a profile that is not the final remaining profile
- **THEN** the system removes that profile's credential and metadata and cannot use the deleted API Key for future requests

### Requirement: Existing single-profile settings migrate without data loss

The system SHALL migrate an existing installation that has one legacy API URL and one legacy API Key into a named profile on first load. The migrated profile MUST retain the legacy values, receive a deterministic user-visible default name, and become active. Migration MUST be backward-compatible and MUST NOT require manual file editing.

#### Scenario: Migrate legacy settings with a key
- **WHEN** the application loads legacy settings containing an API URL and a securely stored API Key but no profile list
- **THEN** it creates one named active profile containing those values and persists the new profile representation after the next successful save

#### Scenario: Migrate legacy settings without a key
- **WHEN** the application loads legacy settings without an API Key
- **THEN** it creates the named profile with an empty credential, keeps the profile editable, and reports the missing credential when the user attempts a connection or translation

### Requirement: Configuration profiles are collapsible

The configuration page SHALL display each API profile as a collapsible section whose header shows the profile name and active status without showing the API Key. The page MUST avoid expanding every profile at once; selecting a profile MUST expand or focus that profile for editing, while collapsing it MUST leave the profile available in the selector.

#### Scenario: Collapse profile details
- **WHEN** the user collapses a profile section
- **THEN** its API URL, API Key, and editing controls are hidden while its name and active indicator remain visible

#### Scenario: Open a selected profile
- **WHEN** the user selects a profile from the selector or opens its header
- **THEN** that profile's details expand and its saved values are loaded into the editing controls

#### Scenario: Add a profile without expanding all profiles
- **WHEN** the user chooses to add a profile
- **THEN** the system creates an editable profile section for the new profile and leaves unrelated profile sections collapsed

### Requirement: Profile lifecycle preserves a usable active configuration

The system MUST maintain at least one profile after migration or initialization. It MUST prevent deleting the last profile, and deleting the active profile MUST select and persist another existing profile before the deleted profile is removed from runtime use.

#### Scenario: Prevent deleting the last profile
- **WHEN** the user attempts to delete the only saved profile
- **THEN** the system refuses the operation and tells the user that at least one profile must remain

#### Scenario: Delete the active profile
- **WHEN** the user deletes the currently active profile while another profile exists
- **THEN** the system selects another existing profile, updates the selector and runtime configuration, and removes the deleted profile
