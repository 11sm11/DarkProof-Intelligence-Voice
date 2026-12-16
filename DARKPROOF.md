# DarkProof Intelligence

> **Now Vocal MOE.** This project was renamed Vocal MOE at beta 1.0 (new name, icon and app id
> `com.vocalmoe.app`). This file stays the record of changes from upstream BigMoeOnEdge that the
> Apache License 2.0 requires. Fork trail: BigMoeOnEdge (Helldez) → DarkProof Intelligence → Vocal MOE.

DarkProof Intelligence is a fork of [BigMoeOnEdge](https://github.com/Helldez/BigMoeOnEdge) by
Helldez, licensed under the Apache License 2.0 (see `LICENSE` and `THIRD_PARTY_LICENSES`).
"BigMoeOnEdge" and its logo belong to their owners; this fork does not use them as its brand.

Goal: the BigMoeOnEdge phone app, plus an agent with tools — web search, page reading, device
information, and tools the agent can create or download, run in a sandbox, with per-tool
permissions and approval.

## How the phone's tools work

The engine (`bmoe-server`) may not start programs on Android, and upstream's phone app runs it
`--chat-only` (no tools). This fork:

1. **Engine:** speaks MCP over HTTP (`server/mcp_http.cpp`, plain http on loopback) besides stdio,
   and reads such servers even in `--chat-only` and on Android. A server marked
   `"trust": "read"` in `mcp.json` has read-only tools: they are offered in plain chat (no
   workspace) and run without an approval card. `"prefix": false` keeps the tools' own names.
   In plain chat with such tools, a short system prompt gives the date and when to use them.
2. **App:** runs a small MCP server inside its own process (`tools/ToolServer.kt`, loopback, random
   port, bearer key, `mcp.json` written 0600 before the engine starts) with three tools:
   - `web_search`: DuckDuckGo's HTML results (no key), Wikipedia search as the fallback.
   - `web_fetch`: a page as plain text (main content, no scripts/menus), redirects followed by hand
     so no hop reaches the phone or its local network.
   - `device_info`: model, chip, Android, memory, storage, battery, thermal, network, time.
3. **Chat UI:** tool calls show as cards (🔎 📄 📱 📍 📅 📋 🧩) that open to what the tool returned.
4. **Settings > Tools:** a master switch; web search on/off with the provider (DuckDuckGo default, or
   Brave Search / Tavily with the person's key, or their own SearXNG); device info; location,
   calendar (read-only) and clipboard, each off until switched on (asking Android's permission).
   The engine re-lists the app's tools every round, so a switch applies to the next message.
5. **Tools the model adds** (`tools/Scripts.kt`, `tools/CustomTools.kt`): `create_tool` (the model
   writes JavaScript), `install_tool` (a JSON definition from a URL) and `tool_catalog` (the
   project's catalog, `darkproof/tools/`). Each new or changed tool is shown to the person with its
   code and the hosts it may reach, and saved only on Allow. It runs in Rhino with no Java/Android
   access (class shutter, safe standard objects), may call only its approved hosts (every redirect
   hop checked, public addresses only), at most 8 requests and 25 s per run.
6. **Report:** every answer has Report (reason + note), kept on the phone and sent to a form once
   `REPORT_FORM_URL`/`REPORT_FORM_FIELDS` (or `REPORT_EMAIL`) are set in `app/build.gradle`.

## Release

- Version 1.0.0-beta.8 (versionCode 107), on BigMoeOnEdge 0.56.0, targetSdk 36, native libraries 16 KB-aligned.
- Release builds are signed with the upload key in `C:\Users\Alex\DarkProof-keys` through
  `examples/android/keystore.properties` (both outside git). Debug builds keep the debug key.
- Store texts, privacy policy, Data safety and content-rating notes: `darkproof/store/`.

## Changes from upstream

Apache-2.0 section 4(b): files changed in this fork are listed here and carry a `DarkProof` comment
where the change is made.

| File | Change |
|---|---|
| `examples/android/app/build.gradle` | `applicationId` `com.darkproof.intelligence` (installs beside upstream's app); `ndkVersion` so native libraries are stripped |
| `examples/android/app/src/main/res/values/strings.xml` | App name "DarkProof Intelligence" |
| `server/mcp.h`, `server/mcp.cpp` | MCP servers by `url` (plain http), `headers`, `trust`, `prefix` |
| `server/mcp_http.h`, `server/mcp_http.cpp` | New: the HTTP transport for MCP |
| `server/CMakeLists.txt` | `mcp_http.cpp` in `bmoe_server_core`, linked with cpp-httplib |
| `server/agent.cpp` | Trusted MCP tools in plain chat, no approval for them; short prompt; card titles |
| `server/server_run.cpp` (was `http_server.cpp` before 0.56) | Read http MCP servers in `--chat-only` and where programs may not start |
| `examples/android/app/src/main/java/io/bigmoeonedge/app/tools/*` | New: the app's tool server and tools |
| `examples/android/app/src/main/java/io/bigmoeonedge/app/engine/EngineService.kt` | Start the tool server before the engine; notification title |
| `examples/android/app/src/main/java/io/bigmoeonedge/app/chat/ChatModels.kt`, `Transcript.kt` | Tool items' fields; argument deltas ignored |
| `examples/android/app/src/main/java/io/bigmoeonedge/app/ui/ChatItems.kt` | Tool cards; empty tool-call rounds not drawn |
| `examples/android/app/src/main/java/io/bigmoeonedge/app/ui/Theme.kt` | Wordmark "DarkProof" in upstream's display face; one mark for both themes (`logoRes`) |
| `examples/android/app/src/main/java/io/bigmoeonedge/app/ui/StatusLogo.kt`, `res/drawable/ic_logo_ink.xml` | The DarkProof mark instead of upstream's mascot (Moe) in the status; the dark-theme mark is the same tile |
| `examples/android/app/src/test/java/io/bigmoeonedge/app/tools/WebToolsTest.kt` | New: parser and protocol tests |
| `examples/android/app/src/test/java/io/bigmoeonedge/app/tools/ScriptToolsTest.kt` | New: sandbox, validation, catalog and provider tests |
| `examples/android/app/src/main/java/io/bigmoeonedge/app/ui/ToolsSettings.kt`, `ReportDialog.kt`, `data/Reports.kt` | New: Settings > Tools, tool approval dialog, Report |
| `examples/android/app/src/main/java/io/bigmoeonedge/app/MainActivity.kt` | Tool approval dialog over every screen; edge-to-edge insets (targetSdk 36) |
| `examples/android/app/src/main/java/io/bigmoeonedge/app/ui/SettingsScreen.kt` | Tools section; app and engine version line |
| `examples/android/app/src/main/AndroidManifest.xml` | Location and calendar permissions (asked when the person enables those tools) |
| `examples/android/app/src/main/res/*` (launcher icon, logo, colors) | DarkProof's own icon and mark |
| `scripts/build-android.ps1` | `ANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON` (16 KB pages) |
| `darkproof/` | New: tool catalog (`tools/`), store assets and documents (`store/`) |
| `catalog/models.json` | Qwen3.6-35B-A3B and Qwen3.8-Flash-Next come with their vision projectors (`mmproj-…-Q8_0.gguf`) |
| `examples/android/app/src/main/java/io/bigmoeonedge/app/data/Library.kt`, `ui/ModelsScreen.kt`, `engine/Engine.kt` | "reads images" on a model with its projector; "Add image reading" fetches a missing one |
| `engine/Advisor.kt`, `ui/ModelsScreen.kt`, `ui/AdvisorSection.kt` | Private edition: the Models screen's checks (each model's header) and model discovery ask Hugging Face only after a tap (`Advisor.online`) |
| `examples/android/app/build.gradle`, `data/Reports.kt`, `ui/ChatItems.kt`, `tools/ToolPrefs.kt`, `ui/ToolsSettings.kt`, `ui/SettingsScreen.kt` | Two editions: `dev` = Private edition (GitHub; no Report, internet tools off by default), `play` = Google Play (Report) |
| `.gitmodules`, `third_party/llama.cpp` | Submodule points at `actudoran8-source/llama.cpp` branch `darkproof/main`: a mirror of Helldez's fork at the commit upstream pins (it includes Qwen4 since 0.52). When upstream rebases its fork (0.56), darkproof/main takes the new pin through a merge commit with the same tree, so the branch only moves forward. Until beta.4 it carried a Qwen4 backport, kept in that fork as tag `darkproof-beta.4`. Merge upstream locally (`git merge upstream/main`), never with GitHub's "Sync fork" |
| `chat/ImageDetail.kt`, `chat/ImageShrink.kt`, `ui/ImageSettings.kt`, `ui/ChatScreen.kt`, `engine/Engine.kt` | Settings > Images: image-token cap (default 512, synced to the engine on every start) and photos shrunk/rotated before sending |
| `server/main.cpp` | Android: the engine runs at lower CPU (nice 10) and I/O priority than the app's screen |
| `ui/LargeModel.kt`, `ui/ChatScreen.kt`, `ui/ChatItems.kt` | "Very large model: please wait" note for a model many times the phone's memory; an empty thinking block is not drawn |
| `examples/android/app/src/main/java/io/bigmoeonedge/app/voice/Voice.kt` | New: voice. Speech to text (SpeechRecognizer) and finished replies read aloud through SherpaTTS (`org.woheller69.ttsengine`) as the system TTS engine; off by default |
| `ui/ChatScreen.kt` | Mic button + voice switch in the composer |
| `examples/android/app/src/main/java/io/bigmoeonedge/app/MainActivity.kt` | Voice init/shutdown |
| `examples/android/app/src/main/AndroidManifest.xml` | `RECORD_AUDIO` (asked at the first mic tap) + `<queries>` for SherpaTTS and the speech recognition service |
| `examples/android/app/src/main/res/drawable/ic_mic.xml`, `ic_volume_up.xml`, `ic_volume_off.xml`, `ic_stop.xml` | New: the composer's voice icons |
| `ui/VoiceSettings.kt`, `ui/SettingsScreen.kt`, `voice/Voice.kt`, `AndroidManifest.xml` | Settings > Input/Output Audio: SherpaTTS or Google Speech Services out, Android default or Whisper (on-device, `org.woheller69.whisper`) in; a privacy note |
| `voice/Call.kt`, `voice/CallTurns.kt` (new), `voice/Voice.kt`, `ui/ChatScreen.kt`, `res/drawable/ic_call.xml`, `ic_call_end.xml` (new), `test/.../CallTurnsTest.kt` (new) | Hands-free call: handset beside the mic; beep, listen, beep, send, reply read aloud, again; three quiet turns, Stop or leaving the chat end it |

## Branches

- `main`: mirror of upstream `main`.
- `darkproof/main`: this fork's work. Rebase onto upstream regularly; keep changes in separate
  modules where possible so rebases stay cheap.

## Roadmap

1. Rebrand and own signing key; build and install on a test phone. *(done)*
2. Web search, page reading and device info in plain chat. *(done)*
3. Settings: tools on/off, search provider choice (DuckDuckGo, Brave/Tavily key, own SearXNG). *(done)*
4. More phone tools behind runtime permissions: location, calendar, clipboard. *(done; photos: the
   chat's existing attach/camera, for a model with a vision projector)*
5. Self-made and downloaded tools: sandboxed JavaScript with approved hosts, approval dialog,
   catalog. *(done; signing the catalog is still open)*
6. Google Play release: target SDK, 16 KB pages, release signing, Report, privacy policy, store
   texts *(done)*; developer account, report form, closed test (12 testers, 14 days) *(the person's)*.
