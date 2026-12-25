# Red Lines

These constraints are mandatory. If a task conflicts with any red line, stop and ask for confirmation before continuing.

## Platform Red Lines

- `minSdk = 17` is a hard red line.
- Android 4.2.2 / API17 behavior must remain supported.
- Do not introduce dependencies, Android framework APIs, navigation patterns, media APIs, audio APIs, or background execution approaches that require `minSdk > 17`.
- Do not "fix" compatibility problems by raising `minSdk`, `target` assumptions, or dependency baselines.
- Java/Kotlin bytecode must remain compatible with the project's current Android toolchain constraints.

## Third-Party Reference Red Lines

- `KugouMusic.NET/` is a third-party/reference project in this workspace.
- Do not modify files under `KugouMusic.NET/` unless the user explicitly asks for changes to that project.
- Code health, bootstrap, and Android implementation tasks must ignore `KugouMusic.NET/` as project source.
- Kugou behavior in the Android app must be traceable to `KugouMusic.NET/` reference code or stop for clarification.

## Architecture Red Lines

- Do not add new responsibilities to `MainActivity.kt`; extract focused binders/controllers/renderers first.
- Do not create or expand god files, god classes, god components, or god functions.
- Do not mix UI rendering, source API protocols, playback queue state, persistence, and native DSP internals in one unit.
- Do not perform large architecture changes during execution without updating scope/plan first.
- Do not add a new Activity, Fragment, or page shell if it regresses API17 compatibility, left-side navigation, background playback, steering-wheel/media buttons, foreground notification, or floating window behavior.

## Size Red Lines

- Manually maintained general source file red line: 2000 lines.
- Entry point red line: 1800 lines.
- Declarative UI file red line: 2500 lines.
- Class/component/service red line: 1500 lines.
- Function/method red line: 300 lines.

Existing files above red line must be treated as refactoring targets, not convenient places for more behavior.

## Dependency Red Lines

- Do not introduce a third-party dependency without documenting why existing project tools are insufficient.
- Do not introduce a dependency whose manifest, bytecode, transitive APIs, or runtime behavior conflicts with API17.
- Do not replace the current legacy-compatible playback route with a higher-API media stack unless the user explicitly approves a new scope.

## Security / Performance Red Lines

- Do not log secrets, session keys, tokens, phone numbers, or private API credentials.
- Do not send secrets, session keys, tokens, cookies, passwords, verification codes, phone numbers, full URL queries, auth headers, private API keys, or reusable device credentials to PostHog or runtime logs.
- Do not mark a new feature Done if key user actions, async request failures, state transitions, and crash-prone paths have no diagnostic evidence path.
- Do not block the UI thread with network, disk, native DSP, or heavy parsing work.
- Do not add high-frequency UI polling on the target low-end head unit.
- Do not use PostHog as a raw log sink for high-frequency progress ticks, audio frame/DSP per-buffer state, UI redraws, or full HTTP payloads.
- Do not hide playback, cache, network, auth, or native fail-open errors just to keep UI green.

## Head-Unit System Red Lines

- **禁止禁用或冻结系统高德**（`com.autonavi.amapauto` / `/system/app/Auto_V2.7.8.24225_C04010328001_MQB.apk`）：实机验证会导致车机**无 GPS 信号**。
- 系统瘦身列表（`SystemDebloatManager`）不得包含或停用系统高德；卸载高德更新包时仅允许 `pm uninstall` 移除 `/data/app` 更新包，严禁将 `/system/app/Auto_V*.apk` 重命名为 `.disabled`/`.bak` 或执行 `pm disable`。
- `com.jsbd.vradapter`（`SpeechAdapt.apk`）：实机测试发现是否启用暂不影响当前使用，已在语音设置页预留“一键解冻 / 禁用”双向入口按需切换。
