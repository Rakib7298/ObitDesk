# :core:design

## Responsibility
OrbitDesk crystal/liquid glass Material 3 design system: Carbon Dark & Creamy Blue Light semantic tokens, 8dp spacing grid, typography scale (including tabular/diagnostic monospace), reduced-motion + lifecycle-aware orbital hero, all 23 reusable Compose components, adaptive phone/tablet scaffold, and Compose previews.

## Public API
- Theme & Tokens: `OrbitDeskTheme`, `OrbitSemanticColors`, `LocalOrbitColors`, `LocalOrbitTypography`, `LocalReducedMotion`, `OrbitSpacing`, `OrbitRadius`
- Components (23): `GlassSurface`, `GlassCard`, `BentoTile`, `ProviderIcon`, `AccountCard`, `StatusPill`, `QuickAction`, `PromptComposer`, `ResponseCard`, `CompareColumn`, `BroadcastTargetRow`, `NetworkStatusCard`, `ProxyProfileCard`, `VpnStatusCard`, `NoteCard`, `PromptTemplateCard`, `SettingsRow`, `AdaptiveBottomBar`, `LoadingSkeleton`, `EmptyState`, `ErrorState`, `PermissionExplanationSheet`, `SecureUnlockSheet`
- Layout & Hero: `OrbitAdaptiveScaffold`, `OrbitOrbitalSphere`

## Test Command
```bash
cd android && ./gradlew :core:design:test :core:design:lint
```
