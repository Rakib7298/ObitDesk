# :core:common

## Responsibility
Shared Kotlin primitives, injectable coroutine dispatchers (`OrbitDispatchers`), and version metadata types used across all OrbitDesk Android modules.

## Public API
- `OrbitVersionMetadata`
- `OrbitDispatchers` / `DefaultOrbitDispatchers`

## Test Command
```bash
cd android && ./gradlew :core:common:test
```
