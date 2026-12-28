# :core:database

## Responsibility
Local-first Room persistence implementing the exact 14 approved OrbitDesk entities (`providers`, `accounts`, `session_profiles`, `secret_metadata`, `prompt_templates`, `notes`, `tasks`, `task_targets`, `proxy_profiles`, `account_proxy_assignments`, `vpn_profiles`, `app_settings`, `attachments`, `audit_events`) with UUID keys, UTC epoch-ms timestamps, foreign keys, indexes, schema export (`schemas/`), and non-destructive migration enforcement.

## Security Contract
Room stores opaque `vault_key_id` references in `secret_metadata` ONLY — zero raw API keys, cookies, tokens, proxy passwords, or VPN credentials exist in any table.

## Test Command
```bash
cd android && ./gradlew :core:database:test :core:database:lint
```
