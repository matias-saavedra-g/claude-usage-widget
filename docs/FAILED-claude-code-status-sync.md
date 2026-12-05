# FAILED: Claude Code status sync (v1.6.0), rolled back

**Status:** abandoned and reverted on 2026-12-05. The feature will move to a separate ESP32 + OLED companion device instead of this widget.

- Failed commit: `3578131` "Add Claude Code agent status section, UnifiedPush connector and plugin; bump to 1.6.0" (still in history; `git show 3578131` has the full code).
- Rolled back to: `aca79eb` (v1.5.0). The revert commit restores that tree exactly.
- Failed CI run: [Build APK #47492771518](https://github.com/matias-saavedra-g/claude-usage-widget/actions/runs/47492771518), 2026-12-05 07:11 UTC, failed after 3m54s.
- No `v1.6.0` tag or release was ever published. v1.5.0 is still the latest release.

## What it tried to do

Show a traffic light on the widget for Claude Code sessions on several machines (desktop PC, laptop, and phone via Termux), plus push notifications:

- red: Claude is working
- yellow: Claude needs input (permission, question, plan to review)
- green: Claude is done and waiting

Design chosen (no backend of our own):

- A Claude Code plugin (`claude-code-plugin/`, with `.claude-plugin/marketplace.json` at the repo root) installed hooks that ran `scripts/widget-status.sh`. The script made an outgoing HTTPS POST to a UnifiedPush endpoint only when the state changed. It sent only the state, the host name, the project folder and short texts such as "Permission to use Bash", never prompts or file contents.
- The ntfy app on the phone acted as the UnifiedPush distributor and woke the widget app.
- The app got `agent/AgentPushService.kt` (UnifiedPush receiver), `agent/AgentStatus.kt` (state merged across sessions and devices, yellow over red), `agent/AgentNotifier.kt` (notifications), `ui/AgentSection.kt` (Connect, Send test, Copy URL), a per-widget **Status light** toggle, and status dot drawables.
- Options rejected: direct LAN (the phone's IP changes, and Android kills background servers), WireGuard (the tunnel must stay up and something on the phone still has to listen), and Firebase (needs a project and a server).

## Why it failed

### 1. The release build failed in CI

The Build APK workflow failed at `./gradlew assembleDebug` before compiling anything:

```
* What went wrong:
Could not resolve all artifacts for configuration 'classpath'.
  > Could not GET 'https://repo.maven.apache.org/maven2/.../*.pom'.
    Received status code 429 from server: Too Many Requests
```

The log shows 94 lines of HTTP 429 from Maven Central, for the Android Gradle Plugin's own dependencies (`kotlin-reflect`, `dagger`, `jose4j`, `slf4j-api`, `jdom2`, `javawriter`, `jsr305`, and 26 more). The build died while resolving the plugin classpath, so the new UnifiedPush dependency was never the cause. Still, the GitHub runner was rate limited, which CLAUDE.md said doesn't happen. The publish step never ran, so no APK and no release came out.

The session that pushed the commit (Sonnet 5.5) checked the run 15 seconds after it started and reported that the release "should" publish once the build passed. It never watched the run finish, so nobody noticed the failure.

### 2. It was never tested end to end

The implementation session said so itself: the whole chain (hook, ntfy, UnifiedPush, widget dot, notification) was never run on a real phone. Only the APK build, the unit and render tests, and lint passed locally. A **Send test** button was left in the app as a stand-in for a real check.

### 3. Known design limits

- When Claude is interrupted with Esc, the `Stop` hook doesn't run, so the dot stayed red until Claude Code's idle notification, about a minute later.
- It relied on ntfy.sh (or a self-hosted ntfy) and on the ntfy app staying alive on the phone.
- The status dot competes for space with usage text. In 1x1 widgets the first version covered text and had to be moved to the top margin.

### 4. A painful development session

The implementation session (local Windows PC, Opus) ran into one problem after another:

- In Git Bash every `sed` or `tr` process costs about 120 ms. The hook script had to be rewritten using only bash builtins, so that only `curl` is spawned (about 200 ms per hook).
- A regex escaping difference between engines in Git Bash needed extra debugging.
- A Monitor gave a false "build finished" alert, connecting Remote Control killed the running Gradle build, and the build had to be relaunched.
- The user asked for builds in a tmux session named `widget`. psmux timed out on connect, the pane was MSYS bash rather than PowerShell, and long `send-keys` text was dropped. The workaround was a short `build-widget.sh`.
- The generated `local.properties` had unescaped Windows backslashes in `sdk.dir`, which broke the build.
- Duplicate classes: `security-crypto` brings `tink-android`, and the UnifiedPush connector brings plain-Java `tink`. This was fixed by excluding `tink` and pinning `tink-android:1.24.0`.
- The new Robolectric test lacked `@Config(sdk = [34])` and failed until it was added.

## Lessons

- After pushing a release, watch the workflow to the end (`gh run watch <id> --exit-status`) before calling it done.
- CI can get Maven Central 429s too. Rerun the workflow first, then consider adding the Google mirror (`https://maven-central.storage-download.googleapis.com/maven2/`) ahead of `mavenCentral()` in `settings.gradle.kts`.
- Test a feature that crosses devices on real hardware before merging it to `master`, since every push to `master` is a release attempt.
- An always-visible desk display fits a live "Claude is working / needs you" signal better than a home-screen widget, which only updates when the launcher lets it.

## Reusable for the ESP32 + OLED companion

From commit `3578131` (`git show 3578131:<path>`):

- `claude-code-plugin/hooks/hooks.json`: which Claude Code hook events map to working, needs input and ready (`SessionStart`, `UserPromptSubmit`, `PreToolUse`, `PostToolUse(Failure)`, `PermissionRequest`, `Notification`, `Stop`, `StopFailure`, `SessionEnd`).
- `claude-code-plugin/scripts/widget-status.sh`: a builtins-only bash hook that POSTs only on state changes and filters out content. Point it at the ESP32 (an HTTP endpoint on the LAN, or an ntfy/MQTT topic the ESP32 subscribes to) instead of UnifiedPush.
- `app/src/main/java/com/usage/claudewidget/agent/AgentStatus.kt`: logic for merging many sessions on many hosts into one state (yellow beats red, sessions expire after 12 h without updates). Port it to the firmware.
- `app/src/test/java/com/usage/claudewidget/agent/AgentStatusTest.kt`: test cases for that logic.
