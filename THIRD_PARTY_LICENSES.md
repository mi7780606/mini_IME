# Third-Party Licenses & Notices

Mini IME is licensed under the Apache License, Version 2.0 (see [LICENSE](LICENSE)).
This application bundles or builds upon the following third-party open-source components and offline data assets.

---

## Native Engines & Conversion Libraries

### 1. Mozc (Google Japanese Input)
- **Repository**: https://github.com/google/mozc
- **License**: BSD-3-Clause License (and third-party dictionary notices distributed by upstream Mozc, including IPAdic / Sudachi / Unicode CLDR data compiled into `mozc.data`)
- **Usage in Mini IME**:
  - `libmozc.so`: Native Japanese Kana-Kanji conversion engine (JNI)
  - `mozc.data`: Compiled offline Mozc dictionary data
  - `:mozc-protocol`: Protocol Buffer message definitions (`commands.proto`, `config.proto`, `user_dictionary_storage.proto`, etc.)

### 2. llama.cpp (azooKey / Zenzai fork)
- **Repositories**:
  - Upstream `llama.cpp`: https://github.com/ggml-org/llama.cpp
  - azooKey `llama.cpp` fork (Zenzai): https://github.com/azooKey/llama.cpp
- **License**: MIT License
- **Usage in Mini IME**:
  - `libzenzai_llama.so`: On-device offline neural Kana-Kanji conversion backend (`ZenzaiJni`)

---

## Android & Kotlin Libraries

### 3. AndroidX & Jetpack Libraries
- Includes `androidx.core:core-ktx`, `androidx.lifecycle:*`, `androidx.activity:activity-compose`, `androidx.compose.*` (UI, Material3, Material Icons Extended), `androidx.navigation:navigation-compose`, `androidx.datastore:datastore-preferences`, `androidx.room:*`, and `androidx.browser:browser`.
- **License**: Apache License, Version 2.0

### 4. Kotlin Standard Library & Kotlinx Libraries
- Includes `kotlin-stdlib`, `kotlinx-coroutines-android`, and `kotlinx-serialization-json`.
- **License**: Apache License, Version 2.0

### 5. Protocol Buffers (Java Lite)
- **Repository**: https://github.com/protocolbuffers/protobuf
- **License**: BSD-3-Clause License
- **Usage in Mini IME**: Serialization of Mozc JNI command messages in `:mozc-protocol`.

### 6. JUnit 4 (Unit Tests Only)
- **Repository**: https://github.com/junit-team/junit4
- **License**: Eclipse Public License 1.0 (test dependency only; not packaged into the APK).

---

## Bundled Offline Word Lists

- `app/src/main/assets/en_words.txt`: Curated frequency-ranked offline English word list created for Mini IME's English input prediction and typo correction, distributed under this repository's Apache License 2.0.
- `app/src/main/assets/ja_en_proper_dict.tsv`: Curated offline Japanese-reading to English / proper-noun lookup table created for Mini IME, distributed under this repository's Apache License 2.0.
- `app/src/main/assets/katakana_en_dict.tsv`: Offline Katakana-loanword to lowercase English dictionary (compressed inside APK) derived from:
  - **EJDict-hand** (https://github.com/kujirahand/EJDict) — **CC0 1.0 Universal (Public Domain)**
  - **CMU Pronouncing Dictionary (`cmudict`)** (https://github.com/cmusphinx/cmudict) — **BSD-2-Clause License** (`Copyright (C) 1993-2015 Carnegie Mellon University`)

---

## Optional User-Imported AI Models (Not Bundled)

Mini IME does **not** bundle any GGUF neural model weights inside the APK and declares zero `INTERNET` permissions. Users may optionally download and import external `.gguf` models on their own device. Recommended models linked in the Settings catalog are maintained by their respective upstream authors:

- `Miwa-Keita/zenz-v3.5-xsmall-gguf` — https://huggingface.co/Miwa-Keita/zenz-v3.5-xsmall-gguf
- `haruuuuu-1256/sweet-zenz-v1.2-xsmall-gguf` — https://huggingface.co/haruuuuu-1256/sweet-zenz-v1.2-xsmall-gguf
- `haruuuuu-1256/sweet-zenz-v1.2-small-gguf` — https://huggingface.co/haruuuuu-1256/sweet-zenz-v1.2-small-gguf

Please refer to each model repository's model card for its specific license terms.
