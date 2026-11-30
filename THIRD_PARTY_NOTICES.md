# Third-Party Notices & Open Source Credits

This project incorporates open-source components under the following licenses:

---

### Orpheon Extension Sandbox Engine
- **Project:** Orpheon
- **Repository:** https://github.com/kota-zo/Orpheon
- **License:** GNU General Public License v3.0 (GPL-3.0)
- **Copyright:** Copyright (C) Orpheon contributors
- **Description:** Ported sandboxed extension engine (`base/extensions/`), including manifest parser, permission checker, safe networking, Rhino JavaScript execution environment (`ExtensionRuntime`), and audio/download hook contracts (`myspoti.*`).
- **Files Ported / Derived:**
  - `app/src/main/java/com/music/bitchord/extensions/*`
  - `app/src/main/resources/com/music/bitchord/extensions/prelude.js`

---

### Spotui DASH-to-FLAC Remux
- **Project:** Spotui / Orpheon
- **Repository:** https://github.com/Spotui/Spotui (via https://github.com/kota-zo/Orpheon)
- **License:** GNU General Public License v3.0 (GPL-3.0)
- **Copyright:** Copyright (C) Spotui & Orpheon contributors
- **Description:** Pure Kotlin FLAC-in-ISOBMFF MPEG-DASH segment downloader and remuxer to standard `.flac` audio files.
- **File Ported / Derived:**
  - `app/src/main/java/com/music/bitchord/extensions/DashFlacRemux.kt`

---

This software is licensed under the GNU General Public License version 3 (GPL-3.0). See [LICENSE](LICENSE) for the full license text.
