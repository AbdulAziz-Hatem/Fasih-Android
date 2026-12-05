# Contributing to Fasih for Android

Thank you for wanting to help. Contributions are welcome in every part of the project: code, translations, pronunciation, voices, documentation and bug reports.

For anything bigger than a small fix, please open an issue or contact us first, so we can agree on the approach before you spend time on it.

You can write to us in Arabic or English. Please be respectful and constructive in issues, pull requests and every other channel.

## Reporting a bug

When Fasih hits an error, it shows an error window and copies an error report to the clipboard. Please include that report. It already contains the app version, your device, your Android version and the voices in use. Also tell us:

- Your screen reader (TalkBack, Jieshuo, etc.).
- The steps that lead to the problem.

If there is no error report (for example, a wrong behavior without an error), also give the app version (in Android's settings, under Apps, then Fasih), your device and Android version, and the voice you were using.

Send it through [GitHub Issues](https://github.com/PlanetBlindTech/Fasih-Android/issues), the [support account on Telegram](https://t.me/PlanetBlindTech), or by email to planetblindtec@gmail.com.

**Security problems:** please don't report them in a public issue. Email us instead, and we will reply as soon as we can.

## Suggesting a feature

Open an issue that describes the problem the feature solves and who it helps, not only the feature itself. This helps us find the best way to solve it.

## Pronunciation problems

Copy the exact text that was read wrongly, and tell us how it was read and how it should be read.

Fasih follows one rule: **it reads what the user wrote**. It does not correct the user's words. For example, "2 ساعة" is read as written, even though it is not grammatical. A fix must not change how correct text is read.

The built-in pronunciation dictionary is `app/src/main/assets/Dictionaries/Default-dic.json`, and emoji names are in `app/src/main/assets/Dictionaries/emojis.json`.

Problems in the sound of a voice itself (not in how the text is prepared) belong to whoever trained it: our team for the voices described in [docs/en/voices.md](docs/en/voices.md), and [Riad Assoum's Fasih repository](https://github.com/riadassoum/Fasih) for the other Fasih voices.

## Translating the interface

The interface is available in 26 languages, in the `app/src/main/res/values*` folders.

- Every new or changed string must be added to all 26 files. If you cannot translate it into some languages, say so in your pull request and we will take care of them.
- Keep placeholders such as `%1$s` and `%d` exactly as they are.
- Arabic is the main language of the app, so Arabic strings get the closest review.

## Adding a voice

Voices are not built into the app. They are listed in `catalog/voices.json`, and the app downloads them from the links there.

To suggest a voice, open an issue with its source, the data it was trained on, its license and a short sample.

- The voice's license must allow us to redistribute it.
- If the voice is based on a real person's voice, whether through recordings or voice cloning, we need that person's consent.
- Fasih voices are trained with Riad Assoum's toolkit (see `native/fasih-engine/TRAINING.md`). Standard voices follow RHVoice's [guide to creating a new voice](https://github.com/RHVoice/RHVoice/wiki/Creating-a-new-voice-for-RHVoice).
- A voice that we add is documented in [docs/en/voices.md](docs/en/voices.md) and [docs/ar/voices.md](docs/ar/voices.md): who trained it, the data it was trained on, and how.
- GitHub does not accept files larger than 100 MB in the repository, so larger voice packages are published as release files.
- Never change the `id` of an existing voice in the catalog. Installed voices depend on it.

## Documentation

- The README and the user guides are in English and Arabic (`docs/en` and `docs/ar`). A change in one language must be made in the other as well.
- Describe only what the app really does, and check every count and name against the app and the catalog.

## Code

### Building

The app is written in Java, and its native libraries in C and C++. You need JDK 17 and the Android SDK (compile SDK 36). The app runs on Android 5.0 (API 21) and later.

```
./gradlew assembleDebug
```

Release signing is read from `keystore.properties`, which is not in the repository. Your debug build is signed with your own key, so you have to uninstall the official app before installing it.

The native libraries are prebuilt in `app/src/main/jniLibs`, and their sources are in `native/`. If your change touches native code, open an issue first so we can agree on how to rebuild them.

### Rules

- **Accessibility comes first.** Every control must work with TalkBack: clear labels, a logical focus order, and no information given by color or sound alone. Test with a screen reader before you open a pull request.
- **Don't break what works.** Test Arabic text, mixed Arabic and English, numbers, symbols and emojis, not only the case you fixed.
- Follow the style of the code around your change.
- When a layout exists in both `res/layout` and `res/layout-v22`, change both.
- Never commit `keystore.properties`, keystores, passwords or tokens.

### Pull requests

1. Fork the repository and create a branch from `main`.
2. Keep the pull request to one topic.
3. Describe what you changed, why, and how you tested it (device, Android version, screen reader).
4. Link the issue it solves, if there is one.

## Rights and licensing

Fasih for Android is developed by the [Planet Blind Tech](https://github.com/PlanetBlindTech) team and is licensed under the [GNU General Public License version 3](LICENSE). The voices our team trained are licensed under the same license, except Adam, which is licensed under CC BY-NC 4.0 for non-commercial use only (see [its license file](voices/English/Adam/LICENSE.md)).

- By contributing, you agree that your contribution is licensed under GPL-3.0, and you confirm that you have the right to submit it.
- Keep copyright notices, [NOTICE.md](NOTICE.md) and the credits intact. Do not remove or change the names of the team or of the authors of the work Fasih builds on.
- Any third-party code or data you add must have a license compatible with GPL-3.0, and must be listed in NOTICE.md.
- If you publish a modified version, GPL-3.0 requires you to state clearly that it is modified. Please also give it a different name and application ID, so users don't confuse it with the official app.
