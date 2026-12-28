# :app

## Responsibility
Android application entry point (`com.orbitdesk.app`), single-source version stamping from `../version.properties`, strict `network_security_config.xml` (no global cleartext traffic), `OrbitDeskApplication`, `MainActivity`, and top-level Compose navigation shell.

## Public API
- `OrbitDeskApplication`
- `MainActivity`
- `OrbitDestination` / `OrbitNavHost`

## Test Command
```bash
cd android && ./gradlew :app:test :app:lint :app:assembleDebug
```
