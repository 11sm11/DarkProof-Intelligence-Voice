<p align="center">
  <img src="darkproof/store/icon-512.png" width="160" alt="Vocal MOE icon: a robot with speech bubbles">
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-Apache--2.0-blue" alt="Apache-2.0"></a>
  <img src="https://img.shields.io/badge/Android-10%2B%20·%20arm64-3ddc84" alt="Android 10+, arm64">
  <img src="https://img.shields.io/badge/status-beta%201.13-orange" alt="Beta">
  <a href="https://github.com/Helldez/BigMoeOnEdge"><img src="https://img.shields.io/badge/fork%20of-BigMoeOnEdge-555" alt="Fork of BigMoeOnEdge"></a>
</p>

# Vocal MOE

**A private AI assistant that runs large language models entirely on your Android phone, and can
use tools: it searches the web, reads pages, checks live prices and weather, knows about your
phone, and can even write new tools for itself, each one shown to you and run in a sandbox.**

No account, no cloud model, no subscription. The model runs on your phone; your chats stay on
your phone.

**Why it exists.** DarkProof Intelligence, the project Vocal MOE comes from, was made to give local LLMs extra abilities. Think of it as
*"DarkProofing"*: when the internet is out of reach or the power has gone down, and you still need to
ask a question or get a task done, you have an intelligence backup in your pocket. It's like a
prepper's knowledge base with extra abilities: one that can *use* the knowledge. Online, it
searches the web and calls its tools; offline, the model and everything it knows keep working on
the phone alone.

<p align="center">
  <a href="https://github.com/11sm11/Vocal-MOE/releases/download/beta-1.13/vocal-moe-beta-1.13.apk"><img src="https://img.shields.io/badge/Download-latest%20APK-2ea44f?style=for-the-badge&logo=android&logoColor=white" height="44" alt="Download latest APK"></a>
  <br>
  <sub>Android 10+ · arm64 · <a href="https://github.com/11sm11/Vocal-MOE/releases/tag/beta-1.13">release notes</a></sub>
</p>

> **Vocal MOE is a fork of [DarkProof Intelligence](https://github.com/actudoran8-source/DarkProof-Intelligence),
> itself a fork of [BigMoeOnEdge](https://github.com/Helldez/BigMoeOnEdge)** by Helldez (Apache-2.0). It keeps BigMoeOnEdge's engine, which runs Mixture-of-Experts models
> larger than the phone's memory by streaming experts from flash, and turns the phone app from a
> plain chat into an **agent with tools**. All credit for the engine goes to the BigMoeOnEdge
> project; its original README is kept at [docs/README-BigMoeOnEdge.md](docs/README-BigMoeOnEdge.md).

## 🎙️ Voice edition (this fork)

Vocal MOE adds voice to DarkProof Intelligence: talk to the AI and hear it answer, all from the chat screen.

<p align="center">
  <a href="https://github.com/11sm11/Vocal-MOE/releases/download/beta-1.13/vocal-moe-beta-1.13.apk"><img src="https://img.shields.io/badge/Download-Voice%20APK-2ea44f?style=for-the-badge&logo=android&logoColor=white" height="44" alt="Download the Voice APK"></a>
  <br>
  <sub>Pre-release · beta 1.13 · <a href="https://github.com/11sm11/Vocal-MOE/releases/tag/beta-1.13">release notes</a></sub>
</p>

- **Read-aloud replies.** Tap the speaker to hear any answer spoken.
- **Mic input.** Tap the mic and speak your question instead of typing it.
- **Hands-free call mode.** Tap the handset next to the mic to take turns with the AI. A short beep
  tells you when it's your turn to talk, and another tells you it heard you, so you never talk over
  each other. The chat text still shows as usual, so you can read along.
- **Choose your engines.** In Settings, under *Input/Output Audio*, pick SherpaTTS or Google Speech
  for the voice, and Android's default recognizer or Whisper for the mic.
- **Fully private if you want it.** Google's engines may send your voice to Google. Pick
  [SherpaTTS](https://github.com/woheller69/ttsEngine) for output and
  [Whisper](https://github.com/woheller69/whisperIME) for input, and your voice never leaves the phone.

This APK is a debug build, so Android will warn that it comes from an unknown source when you install it.
To build it yourself, fork this repo, enable Actions, and run the **ci** workflow; the APK appears
under the run's Artifacts. Details of the changes are in [DARKPROOF.md](DARKPROOF.md).

## Quick tour: chat, web search, Stop (recorded live)

<p align="center">
  <img src="docs/media/beta8-live-tour.gif" width="300" alt="DarkProof on a phone: a first-aid answer written live, a web search, Stop, the Models and Wizard screens">
  <br>
  <sub>Answers are shown being written live; waits are sped up, as labelled in each scene. <a href="https://github.com/actudoran8-source/DarkProof-Intelligence/releases/download/v1.0.0-beta.8/DarkProof-beta8-live-demo.mp4">Video (2 min 12 s, MP4)</a></sub>
</p>

Qwen4-35B-A3B on a POCO F8 Ultra, Private edition 1.0.0-beta.8, in one new chat: a first-aid
question (written at 5.3 tokens/s), a question it answers by searching the web and reading the
page it finds (4.1 tokens/s), and a long answer stopped with **Stop**. Figures are the engine's own.
The first question takes about 100 s before the first word, because the engine reads the app's
instructions first; later questions start in seconds.

## Offline demo: three emergency questions in airplane mode

<p align="center">
  <img src="docs/media/qwen4-offline-demo.gif" width="300" alt="DarkProof answering emergency questions with Qwen4-35B-A3B on a phone in airplane mode">
  <br>
  <sub>Sped up, as labelled in each scene. <a href="https://github.com/actudoran8-source/DarkProof-Intelligence/releases/download/v1.0.0-beta.6/DarkProof-Qwen4-offline-demo.mp4">Full demo video (2 min 13 s, MP4)</a></sub>
</p>

Qwen4-35B-A3B (Q4_K_M, a 36 GB file) on a POCO F8 Ultra with 16 GB of RAM, **airplane mode on and
Wi-Fi off**, in the Private edition 1.0.0-beta.6. The model is larger than the phone's memory, so
the engine streams it from storage. Three questions in one chat, the same three in every run:

1. How do I purify water to make it safe to drink in an emergency?
2. How do I stop heavy bleeding from a deep cut if no ambulance can come?
3. How can I keep my family warm at home during a winter power outage?

Figures are the engine's own, recorded on the phone for each answer (tokens written, writing speed,
time to the first word; every figure per answer: [qwen4-offline-runs.json](docs/media/qwen4-offline-runs.json)).
A token is about three quarters of an English word.

| Run | Water | Bleeding | Heating | Average speed |
|---|---|---|---|---|
| **1 (shown in the demo)** | 505 tokens · 3.5 tok/s · first word 4 s | 599 · 3.1 tok/s · 6 s | 763 · 3.0 tok/s · 7 s | **3.2 tok/s** |
| 2 | 463 · 3.1 tok/s · 6 s | 692 · 3.1 tok/s · 7 s | 533 · 2.7 tok/s · 7 s | 2.9 tok/s |
| 3 | 614 · 3.1 tok/s · 6 s | 601 · 3.1 tok/s · 7 s | 753 · 2.7 tok/s · 8 s | 2.9 tok/s |

The phone was charging and ran the three runs back to back, so later runs were warmer and a little
slower. A warm-up run just before them wrote at 3.4 tok/s; its first question took 101 s to its
first word, because the engine read the app's instructions for the first time (1,068 tokens).
After that they stay in memory, and a question starts answering in 4–8 s.

## Two editions

| | **Private edition** (this GitHub release) | **Google Play edition** |
|---|---|---|
| Where | The APK on this page | Google Play (coming) |
| Reports, analytics, crash or usage data sent anywhere | **None.** There is no Report button and no code path that sends one | Report button on every answer (Google Play requires it for AI apps) |
| Goes online by itself | **Never.** Only when you download a model, or use a web tool you switched on | Same, plus the reports you choose to send |
| Web search, web pages, installable tools | Off until you switch them on (Settings › Tools) | On from the start |
| Everything else (models, vision, tools, sandbox) | Same | Same |

The Private edition is for people who want AI on their own device and nothing else: no account,
no telemetry, no third-party servers unless you send a request there yourself.

## Why Vocal MOE instead of the original BigMoeOnEdge app

BigMoeOnEdge's phone app runs the model in chat-only mode: it knows only what it was trained on,
so it cannot tell you today's gold price, the weather or what happened this morning. Vocal MOE
gives the same on-device model eyes and hands, without giving up privacy or control.

| | **Vocal MOE** | BigMoeOnEdge (Android app) |
|---|:---:|:---:|
| Runs big MoE models on the phone, beyond its RAM (same engine) | ✅ | ✅ |
| Fully on-device model, no account | ✅ | ✅ |
| **Web search** in plain chat | ✅ DuckDuckGo (free, no key), Brave Search, Tavily or your own SearXNG | ❌ |
| **Reads web pages** (clean text, local-network access blocked on every redirect) | ✅ | ❌ |
| **Knows your phone**: model, chip, memory, storage, battery, temperature, network, local time | ✅ | ❌ |
| **Location, calendar (read-only), clipboard**: each off until you switch it on and grant the permission | ✅ | ❌ |
| **Tools the AI writes for itself**: the model writes a small JavaScript tool when it needs one | ✅ | ❌ |
| **Installable tool catalog**: live gold/silver prices, stock, index, futures and crypto quotes, weather, currency conversion | ✅ | ❌ |
| **You approve every new tool**, after seeing its full code and the exact websites it may contact | ✅ | n/a |
| **Sandboxed tools**: no access to the phone, files or Android; approved hosts only; 8 requests and 25 s per run | ✅ | n/a |
| **Settings › Tools**: turn each tool on/off, pick the search provider, inspect or delete tools, takes effect on the next message with no restart | ✅ | ❌ |
| **Tool cards in the chat**: see every search and tool call, tap to read exactly what it returned | ✅ | ❌ |
| **Private edition**: nothing reported, measured or sent anywhere; every internet tool off until you enable it | ✅ | n/a |
| **Report button on every answer** in the Google Play edition (required by Google Play for AI apps) | ✅ | ❌ |
| **Qwen4-35B-A3B** in the model list, the newest Qwen (engine updated for it) | ✅ | ❌ |
| **Sees images out of the box**: Qwen4, Qwen3.6 and Qwen3.8-Flash-Next download with their vision file; one tap adds it to a model you already have | ✅ | add the file by hand |
| **Built for Google Play**: target SDK 36 (Android 16), 16 KB page-aligned native libraries, edge-to-edge layout, release signing, privacy policy, Data safety and content-rating answers | ✅ | ❌ |
| Installs **side by side** with BigMoeOnEdge (its own app id, `com.darkproof.intelligence`) | ✅ | n/a |

### What that looks like

You ask, in an ordinary chat: *"What are gold, the Dow Jones and WTI oil doing right now? Short answer with numbers."*
The model, running on the phone (Qwen3.6-35B-A3B on a POCO F8 Ultra), decides by itself to call
`metal_price` once and `market_quote` twice, then answers:

> - **Gold (XAU):** $3,660.83 / troy oz
> - **Dow Jones (^DJI):** 51,257.32
> - **WTI Crude Oil (CL=F):** $87.44

Every one of those calls appears as a card in the chat that you can open.

## Features

### 🔎 Web search and reading
- **DuckDuckGo** by default: free, no key, nothing to set up.
- Or **Brave Search** / **Tavily** with your own API key, or **your own SearXNG** instance. Keys
  are kept on the phone.
- `web_fetch` turns a page into clean readable text (no scripts or menus). Every redirect is
  checked so a page can never send the request to your phone or your home network.

### 📱 Phone tools
| Tool | What the model can learn | Default |
|---|---|---|
| 📱 Device info | Model, chip, Android version, memory, storage, battery, thermal state, network, screen, local time | On |
| 📍 Location | Where you are (for "weather here", "nearest…") | Off: asks Android's permission when enabled |
| 📅 Calendar | Your upcoming events, **read-only** | Off: asks permission when enabled |
| 📋 Clipboard | What you just copied | Off |

### 🧩 Tools the AI adds
- **`create_tool`**: the model writes a new tool in JavaScript when it needs one, for example a
  price feed it does not have yet.
- **`install_tool`** / **`tool_catalog`**: install ready-made tools from the
  [DarkProof tool catalog](darkproof/tools/):

  | Tool | Source | Keyless |
  |---|---|:---:|
  | `metal_price`: gold, silver, platinum, palladium spot (USD/oz) | gold-api.com | ✅ |
  | `market_quote`: stocks, indices (^DJI), futures (GC=F, CL=F, YM=F), FX, crypto, with day change | Yahoo Finance | ✅ |
  | `weather`: current conditions and up to 7-day forecast, by place or GPS | Open-Meteo | ✅ |
  | `currency_convert`: ECB reference rates, about 30 currencies | frankfurter.dev | ✅ |

- **Nothing runs without you.** A new or changed tool opens a dialog with its purpose, where it
  came from, **its full code** and **the websites it may contact**. It is saved only if you tap
  Allow, and can be switched off, inspected or deleted later in Settings › Tools.
- **The sandbox.** Tools run in an isolated JavaScript engine (Rhino) with no access to Java,
  Android, your files or your other data. They can reach only their approved hosts, never
  private or local addresses, checked on every redirect hop. Each run is limited to 8 requests
  and 25 seconds, and a runaway loop is stopped. All of this is covered by unit tests that try
  to escape.

### 📷 Vision
- Attach photos or take one with the camera (up to 8 per message) and ask about them: read a
  label, a sign or a document, identify a plant, describe a scene. Works offline.
- Qwen4-35B-A3B, Qwen3.6-35B-A3B and Qwen3.8-Flash-Next download together with their vision
  projector. A model already on the phone without it shows **Add image reading**, which fetches
  just that file (0.6 GB; 0.9 GB for Qwen4).
- On the phone each image takes a while to read. **Settings › Images** sets how much of a photo
  the model reads: **Fast** (≈256 image tokens, photo sent at 768 px), **Normal** (≈512, 1024 px,
  the default), **Detailed** (≈1024, 1536 px) or **Full** (the model's maximum, photo as taken).
  Photos are shrunk and turned upright on the phone before they are sent. A camera photo answered
  in under 2 minutes on Fast; with no limit it took over 12.
- **File** in the **+** menu attaches a text file or a PDF to your message, with any model. A text
  file, or a PDF that has text, goes to the model as text before your question; a long file is cut
  to fit the model's context, and the chat says so. A scanned PDF has no text, so its pages are
  sent as images when the model can read images; otherwise the chat says it can't read that PDF.
- **Exit** shuts the app down completely, stopping the engine and clearing its notification: the power button in the chat's top bar, **Exit** in Settings > This app, or the power button on the engine notification, each asking "Exiting application" first.
- **Documents** in Settings holds your documents for on-device search (RAG). Import a quantized
  384-dim ONNX embedding model and its `vocab.txt` there, then add PDFs and plain text files. They
  are indexed on the phone in SQLite with a quantized HNSW search, and when you ask a question the
  most relevant sections are added to the prompt with their sources, while the chat shows
  "searching your documents" and then "found N relevant sections". Searching your documents is off
  by default, so chat is normal chat; turn on **Include documents** in the chat's + menu to search them.

### 🛡️ Privacy and safety
- The model runs **on the phone**. Nothing you type is sent anywhere unless a tool you enabled
  needs to, and then only the tool's request (e.g. a search query) goes to that service.
- No analytics, no crash reporting, no usage statistics, no ads, in either edition.
- Everything is opt-in and visible: every tool can be turned off, every call is shown as a card.
- Google Play edition: **Report** on every answer (reason plus note) for harmful or wrong output.
  The Private edition has no Report button and sends nothing.
- Policy and data practices: [privacy policy](darkproof/store/privacy-policy.md),
  [Data safety](darkproof/store/data-safety.md).

### ⚙️ Inherited from BigMoeOnEdge
- **Runs models that do not fit in memory.** A MoE model uses a few experts per token; the engine
  keeps the shared weights and the most-used experts in RAM and reads the rest from flash. Output
  is the same as with the whole model in memory.
- **Sets itself up** (`--auto`): measures the phone and the model and picks cache size, threads and
  devices; the Plan screen shows each choice.
- **Any MoE model in GGUF**, any quantization (Qwen4-35B-A3B, Qwen3.6-35B-A3B, Qwen3.8-Flash-Next, DeepSeek V4
  Flash, Gemma 4…), plus images with a vision projector.
- On the original project's 12 GB Android test phone: Qwen3.6-35B-A3B at 5-6 tok/s.

## Install

> Vocal MOE is in **beta** and not on Google Play yet (closed testing comes first).

**Download:** get [`vocal-moe-beta-1.13.apk`](https://github.com/11sm11/Vocal-MOE/releases/download/beta-1.13/vocal-moe-beta-1.13.apk)
from the [latest release](https://github.com/11sm11/Vocal-MOE/releases/tag/beta-1.13),
open it on the phone and allow installing from your browser or file manager when Android asks.
Later releases install over it and keep your models and chats. Vocal MOE has its own app id, so it
installs beside an earlier DarkProof Intelligence build instead of replacing it.

**Or build from source** (Windows, Android Studio's JDK and NDK 27):

```powershell
git clone --recursive -b darkproof/main https://github.com/11sm11/Vocal-MOE.git
cd Vocal-MOE
scripts/build-android.ps1                 # native engine, 16 KB-aligned
cd examples/android
./gradlew assembleDevDebug                # app-dev-debug.apk → adb install -r
```

Then open the app, download a model under **Models** (or pick a `.gguf` already on the phone),
and turn on the tools you want under **Settings › Tools**.

Requirements: Android 10 or newer, arm64, ideally 12 GB of RAM or more and free storage for the
model (Qwen3.6-35B-A3B Q4_K_M is about 21 GB).

## Roadmap

- [x] Own app id, brand and signing key
- [x] Web search, page reading and device info in plain chat
- [x] Tool settings and search-provider choice
- [x] Location, calendar and clipboard behind runtime permissions
- [x] Self-made and downloaded tools in a sandbox, with approval and a catalog
- [x] Google Play readiness: SDK 36, 16 KB pages, release signing, Report, privacy policy, store texts
- [ ] Find `.gguf` models already on the phone (folder scan and import)
- [ ] Signed tool catalog
- [ ] Google Play closed test, then release

What this fork changes, file by file, and how the tools work inside: [DARKPROOF.md](DARKPROOF.md).

## Credits and license

Vocal MOE is a fork of [DarkProof Intelligence](https://github.com/actudoran8-source/DarkProof-Intelligence),
which is a fork of **[BigMoeOnEdge](https://github.com/Helldez/BigMoeOnEdge)** by Helldez. Fork trail:
BigMoeOnEdge (Helldez) → DarkProof Intelligence → Vocal MOE. It builds on [llama.cpp](https://github.com/ggml-org/llama.cpp) and ggml. "BigMoeOnEdge"
and its logo, and "DarkProof" and its logo, belong to their owners; Vocal MOE does not use them
as its brand and credits them only as the projects it comes from.

Apache-2.0 ([LICENSE](LICENSE)). The app also carries llama.cpp, ggml, Rhino and other libraries
under MIT, BSD, Apache-2.0, MPL-2.0 and SIL OFL 1.1: [THIRD_PARTY_LICENSES](THIRD_PARTY_LICENSES).
Changes from upstream are listed in [DARKPROOF.md](DARKPROOF.md), as the license requires.
