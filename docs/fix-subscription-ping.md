# Fix: subscription update / negative ping

User report: after pressing subscription update several times, when new
configs (new protocols) arrived or a server config changed, ping showed
negative values and the app had to be closed and reopened.

## Root causes found

1. **Display conflated unmeasured with failed.** `ConfigAdapter` rendered
   `pingVal <= 0` as red `ping: -1ms`. Fresh configs from an update have
   `pingVal = 0` (not measured), so every updated list showed -1 until a
   successful ping — and a failed probe (`analyze` throws, or core returns
   `delay <= 0` for an unsupported new protocol) left the value at 0, i.e.
   -1 forever, with no distinction.
2. **No serialization of updates.** The toolbar guarded re-entry, but
   clipboard import, startup hash check and the update-failed retry called
   `updateSubscription()` directly. Concurrent fetches raced; an older,
   slower response could overwrite a newer list, and the first finisher
   cleared `isUpdating` while the second was still in flight — letting
   ping measure a list about to be replaced.
3. **Ping results not tied to the list they measured.** `pingAll` captured
   the config list and notified rows by index; an update interrupting it
   only interrupted the parent thread, not the staggered child probes.
   Late results were written into superseded config objects, notified by
   stale index into the new adapter, and the ping thread finally persisted
   `AppState.configs` — whatever list was current by then.
4. **Stuck flags.** `isUpdating`/`isPinging` were reset on the happy path
   only; an unexpected throw (e.g. `Libv2ray.setWarpSettings`) left them
   true, so update/ping refused with "please wait" until app restart.
5. **Selection by stale position.** After an update, `selectedConfig` was
   re-derived from the old `selectedPos` without clamping or name matching.

## Fix

- `AppState.configGeneration` (AtomicLong): bumped on update start, list
  replacement and wipe. Ping captures generation + list identity and
  discards results/persistence if either changed.
- `SubscriptionFlows`: AtomicBoolean guards serialize update and ping
  (re-entry is a no-op); ping child threads are tracked and interrupted
  on update; `isUpdating`/`isPinging` reset in `finally`; `servers ==
  "err"` treated as update failure; ping/proto carried over only for
  byte-identical configs (same name + outbounds) — changed/new-protocol
  configs start unmeasured; failed probes record explicit `pingVal = -1`
  and clear stale proto; selection kept by name, else clamped and
  persisted; Auto Connect winner claimed via AtomicBoolean (single VPN
  start) and writes result to the winning config; `connectSelected`
  re-syncs selection via `SelectionRestore.restoreSelection()` first.
- `ConfigAdapter`: three-state ping display — green `ping: Xms`,
  gray `ping: —` (not measured), red `ping: failed`.
- `MainActivity`: `notifyConfigChanged` bounds-checked; wipe bumps the
  config generation.

## Verification

- kotlinc 2.5.0 compile-check of AppState, SelectionRestore,
  ConfigAdapter, SubscriptionFlows against android-37 + manual-build
  deps: exit 0. MainActivity's two small edits were not separately
  compiled (trimmed-classpath supertype errors only; symbols used are
  from the compiled files above).
- Reasoned trace update→ping→update→ping: update replaces list
  (unchanged configs keep ping, changed show `—`), ping measures current
  list and writes correct rows, second update invalidates any in-flight
  probes via generation, next ping re-measures fresh configs; failures
  show `failed`, never a stale -1. No restart needed; MMKV persistence
  only ever writes the current list.
