# License scope and third-party notices

[MIT](../../LICENSE) applies to Muon's original source code and project-authored documentation. It does not relicense third-party works or imply ownership of content shown in screenshots.

- Muon original code: [MIT](../../LICENSE), also packaged verbatim as `assets/licenses/Muon-MIT.txt` in APKs.
- Google Sans Flex font: [SIL Open Font License 1.1](GoogleSansFlex-OFL.txt). The notice is also packaged in the APK's `assets/licenses/`; see [font provenance](../fonts.md).
- Material Symbols icons: [Apache License 2.0](Apache-2.0.txt).
- Libraries packaged in the app: listed with their owners in the [third-party notices](THIRD-PARTY-NOTICES.txt). All are under the Apache License 2.0, except three pieces inside them: the Public Suffix List in OkHttp and Guava ([MPL 2.0](MPL-2.0.txt)), and parts of the Kotlin standard library from ThreeTenBP ([BSD 3-Clause](ThreeTenBP-BSD-3-Clause.txt)) and Boost ([Boost 1.0](Boost-1.0.txt)).
- Gradle wrapper and build-only dependencies retain their respective upstream licenses. The project license does not replace their notices or license obligations.
- Synced lyrics from [LRCLIB](https://lrclib.net) are off until turned on, and credited where they show.
- Album artwork, music, lyrics, artist names and third-party marks visible in documentation or sample screens remain the property of their respective owners. Their appearance is not a license to redistribute those underlying works.

Every `.txt` file here is packaged unchanged in the app's `assets/licenses/` and shown under **Settings > Open-source licenses**. Change both copies together, and add a new library to the notices: `tools/test_ci_docs.py` checks both.

Muon is provided as-is, without warranty. The AI-assisted hobby-project disclosure is in [README](../../README.md); test and audit evidence describes specific commits and checks, not a guarantee of correctness or security.
