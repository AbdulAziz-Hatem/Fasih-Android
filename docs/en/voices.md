# Voices trained by Planet Blind Tech

This page lists all the voices our team has trained. They are available in Fasih for Android, in the [Fasih add-on](https://github.com/riadassoum/Fasih) for the NVDA screen reader on Windows, and in the [Fasih app for iOS](https://testflight.apple.com/join/TT6pD5be). In the add-on and the iOS app, Zayd comes in a version that Riad Assoum retrained with the Fasih recipe.

All our current voices are in Compact quality. We will train our next voices in both Compact and Premium quality.

The other Fasih voices were trained by Riad Assoum and are documented in the [Fasih repository](https://github.com/riadassoum/Fasih/blob/main/docs/ar/02-voices.md). We only host their Android packages.

## 1. Zayd

A male voice in Modern Standard Arabic, trained with the official standard RHVoice architecture, following RHVoice's [official guide to creating a new voice](https://github.com/RHVoice/RHVoice/wiki/Creating-a-new-voice-for-RHVoice). Arabic is not one of the languages RHVoice officially supports, so we built its support ourselves.

- **How it works:** the voice is based on [statistical parametric synthesis](https://en.wikipedia.org/wiki/Speech_synthesis#HMM-based_synthesis), using the open-source [HTS](https://hts.sp.nitech.ac.jp) toolkit and related tools.
- **Dataset:** trained on a synthetic dataset of 10,026 audio clips with fully diacritized reference transcripts, collected from the internet and AI tools.
- **Grapheme-to-phoneme (G2P):** the G2P layer for Arabic letters was written in Foma, based on the Buckwalter transliteration with some modifications.
- **Training environment:** training took a full week on a modest computer with an eight-core processor and 16 GB of RAM.

[Listen to a sample of Zayd](https://raw.githubusercontent.com/PlanetBlindTech/Fasih-Android/main/voices/Arabic/Zayd/Zayd.mp3)

## 2. Fasih voices

These voices were trained with Riad Assoum's Fasih training recipe.

### Aseel

A male voice in Modern Standard Arabic, trained on synthetic data generated with a voice-cloning model, after obtaining the necessary consent from the voice's owner. The data has 10,000 audio clips, about 12 hours.

[Listen to a sample of Aseel](https://raw.githubusercontent.com/PlanetBlindTech/Fasih-Android/main/voices/Arabic/Aseel/Aseel.mp3)

### Reem

A female voice in Modern Standard Arabic, trained on synthetic data generated with the open-source SILMA Arabic TTS v1 model (Apache 2.0). The data has 5,495 audio clips, about 6.1 hours.

[Listen to a sample of Reem](https://raw.githubusercontent.com/PlanetBlindTech/Fasih-Android/main/voices/Arabic/Reem/Reem.mp3)

### Aisha

A calm, composed female voice, trained on synthetic data generated with the open-source SILMA Arabic TTS v1 model (Apache 2.0). The data has 5,693 audio clips, about 8.55 hours.

[Listen to a sample of Aisha](https://raw.githubusercontent.com/PlanetBlindTech/Fasih-Android/main/voices/Arabic/Aisha/Aisha.mp3)

## Premium versions of Zayd and Aseel

Riad Assoum trained Premium versions of Zayd and Aseel from our team's data. They are documented in the [Fasih repository](https://github.com/riadassoum/Fasih/blob/main/docs/ar/02-voices.md).

## License

All these voices are licensed under the same license as the app, the [GNU General Public License version 3](../../LICENSE).
