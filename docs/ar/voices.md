# أصوات فريق كوكب المكفوفين التقني

تحتوي هذه الصفحة على جميع الأصوات التي قمنا بتدريبها، وكلها متاحة في تطبيق فصيح لأندرويد. والأصوات العربية متاحة كذلك في [إضافة فصيح](https://github.com/riadassoum/Fasih) لقارئ الشاشة NVDA على ويندوز، وفي [تطبيق فصيح على iOS](https://testflight.apple.com/join/TT6pD5be)، ويتوفر زيد فيهما بنسخة أعاد رياض أسوم تدريبها بطريقة فصيح.

أصواتنا العربية الحالية بجودة Compact، وصوت آدم الإنجليزي بجودتي Compact وPremium، وسندرّب أصواتنا القادمة بالجودتين.

أما باقي أصوات فصيح فدرّبها رياض أسوم، وشرحها في [مستودع فصيح](https://github.com/riadassoum/Fasih/blob/main/docs/ar/02-voices.md)، ونحن نستضيف نسخها المجهزة لأندرويد فقط.

## أولاً: صوتُ "زَيْد"

صوت رجالي بالعربية الفصحى، دُرِّب وفق معمارية RHVoice القياسية الرسمية، باتباع [تعليمات تدريب الأصوات الرسمية في RHVoice](https://github.com/RHVoice/RHVoice/wiki/Creating-a-new-voice-for-RHVoice). ولأن العربية ليست من اللغات التي يدعمها RHVoice رسمياً، فقد بنينا دعمها بأنفسنا.

- آليةُ العمل: يعتمدُ الصوتُ في جوهرِهِ على آليةٍ تُدعى التركيبُ الإحصائيُّ [statistical parametric synthesis](https://en.wikipedia.org/wiki/Speech_synthesis#HMM-based_synthesis) عبرَ التقنيةِ مفتوحةِ المصدرِ [HTS](https://hts.sp.nitech.ac.jp) بالإضافةِ للأدواتِ ذاتِ صلة.
- مجموعةُ البيانات: دُرِّبَ الصوتُ على مجموعةِ بياناتٍ اصطناعيةٍ تتكونُ من 10026 مقطعٍ صوتيٍّ مع نصوصٍ مرجعيةٍ مَشكُولةٍ جُمِعَت مِنَ الإنترنت وأدواتِ الذكاءِ الاصطناعي.
- التمثيلُ الصوتيُّ (G2P): كُتِبَت طبقةُ التمثيلِ الصوتيِّ للحروفِ العربيةِ (G2P) بلغةِ Foma بالاعتمادِ على أبجديَّةِ Buckwalter مع بعضِ التعديلات.
- بيئةُ التدريب: استغرقت عمليةُ التدريبِ أسبوعاً كاملاً على حاسوبٍ مُتَواضِعٍ بمعالِجٍ ثُمانِيِّ النواة، وذاكِرةٍ عشوائيةٍ تبلغُ سِتَّةَ عَشَرَ جيجابايت.

[استمع إلى عينة من زيد](https://raw.githubusercontent.com/PlanetBlindTech/Fasih-Android/main/voices/Arabic/Zayd/Zayd.mp3)

## ثانياً: أصواتُ فصيح

دُرِّبت هذه الأصوات بطريقة تدريب أصوات فصيح التي وضعها رياض أسوم.

### أَصيل

صوتٌ رجاليٌّ بالعربيةِ الفصحى، دُرِّبَ على بياناتٍ اصطناعيةٍ وُلِّدَت بأحدِ نماذجِ استنساخِ الأصواتِ بعدَ أخذِ الموافقةِ اللازمةِ مِن صاحبِهِ على استخدامِه، وتضمُّ 10000 مقطعٍ صوتيٍّ بنحو 12 ساعةً.

[استمع إلى عينة من أصيل](https://raw.githubusercontent.com/PlanetBlindTech/Fasih-Android/main/voices/Arabic/Aseel/Aseel.mp3)

### ريم

صوتٌ نسائيٌّ بالعربيةِ الفصحى، دُرِّبَ على بياناتٍ اصطناعيةٍ وُلِّدَت عبرَ نموذجِ SILMA Arabic TTS v1 مفتوحِ المصدرِ (Apache 2.0)، وتضمُّ 5495 مقطعاً صوتيّاً بنحو 6.1 ساعاتٍ.

[استمع إلى عينة من ريم](https://raw.githubusercontent.com/PlanetBlindTech/Fasih-Android/main/voices/Arabic/Reem/Reem.mp3)

### عائِشَة

صوتٌ نسائيٌّ هادئٌ ورصين، دُرِّبَ على بياناتٍ اصطناعيةٍ وُلِّدَت عبرَ نموذجِ SILMA Arabic TTS v1 مفتوحِ المصدرِ (Apache 2.0)، وتضمُّ 5693 مقطعاً صوتيّاً بنحو 8.55 ساعاتٍ.

[استمع إلى عينة من عائشة](https://raw.githubusercontent.com/PlanetBlindTech/Fasih-Android/main/voices/Arabic/Aisha/Aisha.mp3)

## ثالثاً: صوت آدم (الإنجليزية)

صوت رجالي بالإنجليزية الأمريكية، بنبرة حوارية تناسب قراءة المحادثات والنصوص اليومية.

- مجموعة البيانات: دُرِّب على تسجيلات مجموعة [RyanSpeech](https://arxiv.org/abs/2106.08468) لـ Rohola Zandie وآخرين، وهي تسجيلات استوديو لمؤدٍّ صوتي محترف واحد، عبر نسخة [idrak_ryanspeech](https://huggingface.co/datasets/m-aliabbas/idrak_ryanspeech).
- المعالجة: بعد تنقية الصوت، وتوحيد التردد إلى 24 كيلوهرتز، وحذف المقاطع المكررة والمنخفضة الجودة، بقي 7851 مقطعاً صوتياً بنحو 6.83 ساعات.
- جودة Compact: صوت إحصائي مدرَّب بمعمارية فصيح، صغير وسريع. حجم حزمته لأندرويد نحو 35 ميجابايت.
- جودة Premium: صوت تجميعي يُركَّب من التسجيلات الحقيقية للمتحدث، فيه 371284 وحدة صوتية بعد التقليم، مضغوطة بترميز Opus مع مواءمة النبرة ومستوى الصوت. حجم حزمته نحو 129 ميجابايت.

حزمة Compact لأندرويد في [مجلد الصوت](../../voices/English/Adam)، وحزمتا الكمبيوتر (Compact لإضافة فصيح، وPremium للكمبيوتر وأندرويد) في [صفحة الإصدارات](https://github.com/PlanetBlindTech/Fasih-Android/releases/tag/voices).

[استمع إلى عينة من آدم (Compact)](https://raw.githubusercontent.com/PlanetBlindTech/Fasih-Android/main/voices/English/Adam/Adam.mp3)

[استمع إلى عينة من آدم (Premium)](https://raw.githubusercontent.com/PlanetBlindTech/Fasih-Android/main/voices/English/Premium/Adam-Premium.mp3)

## نسختا Premium من زيد وأصيل

درّب رياض أسوم نسختي Premium من زيد وأصيل من بيانات فريقنا، وشرحهما في [مستودع فصيح](https://github.com/riadassoum/Fasih/blob/main/docs/ar/02-voices.md).

## الترخيص

جميع هذه الأصوات مرخّصة بالترخيص نفسه الذي يُرخَّص به التطبيق: [رخصة GNU العمومية العامة، الإصدار 3](../../LICENSE)، ما عدا آدم: فهو مرخّص برخصة المشاع الإبداعي غير التجارية [CC BY-NC 4.0](https://creativecommons.org/licenses/by-nc/4.0/deed.ar)، وهي رخصة بيانات تدريبه (RyanSpeech) كما ينشرها صاحبها. لذلك صوت آدم مخصص للاستخدام الشخصي والبحثي والتعليمي غير التجاري فقط، ولا يشمله ترخيص GPL. التفاصيل في [ملف ترخيصه](../../voices/English/Adam/LICENSE.md).
